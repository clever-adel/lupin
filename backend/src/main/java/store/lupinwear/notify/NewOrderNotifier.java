package store.lupinwear.notify;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.HtmlUtils;
import store.lupinwear.content.SiteSettings;
import store.lupinwear.mail.Mailer;
import store.lupinwear.order.OrderService.CustomerChangedOrder;
import store.lupinwear.order.OrderService.OrderPaid;
import store.lupinwear.order.OrderService.OrderPlaced;
import store.lupinwear.payment.PaymentMethods;
import store.lupinwear.payment.PaymentService.TransferSubmitted;

/**
 * Tells the staff about each new order: by email to every active owner and admin account (unless
 * switched off) plus any extra address, by WhatsApp to the numbers set in the dashboard (Settings →
 * New order alerts), and by push notification to every phone or computer a staff member turned it on
 * for. Runs after the order is saved, on its own thread, so a slow or failing message never delays or
 * breaks checkout.
 *
 * <p>An order paid on Paymob's page (card, Paymob wallet, kiosk) is announced only once Paymob confirms the
 * money, never when it is placed: until then it may never be paid, and its stock is released if not.
 */
@Component
public class NewOrderNotifier {

    private static final Logger log = LoggerFactory.getLogger(NewOrderNotifier.class);

    record Order(String reference, String customerName, String customerPhone, String governorate, String city,
            String address, BigDecimal total, String paymentMethod, boolean paid) {

        Order(String reference, String customerName, String customerPhone, String governorate, String city,
                String address, BigDecimal total, String paymentMethod) {
            this(reference, customerName, customerPhone, governorate, city, address, total, paymentMethod, false);
        }
    }

    record Item(String name, String colour, String size, int quantity) {
    }

    private final JdbcClient jdbc;
    private final SiteSettings settings;
    private final Mailer mailer;
    private final WhatsAppGateway whatsapp;
    private final StaffPush push;
    private final StaffTelegram telegram;
    private final String publicBaseUrl;

    public NewOrderNotifier(JdbcClient jdbc, SiteSettings settings, Mailer mailer, WhatsAppGateway whatsapp,
            StaffPush push, StaffTelegram telegram, @Value("${lupin.public-base-url}") String publicBaseUrl) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.mailer = mailer;
        this.whatsapp = whatsapp;
        this.push = push;
        this.telegram = telegram;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderPlaced(OrderPlaced event) {
        Thread.ofVirtual().name("new-order-" + event.reference()).start(() -> {
            try {
                if (paidOnPaymob(event.reference())) {
                    return; // announced by onOrderPaid, once Paymob confirms the money
                }
                notifyOwner(event.reference());
            } catch (RuntimeException e) {
                log.error("New order alert for {} failed: {}", event.reference(), e.getMessage());
            }
        });
    }

    /** Paymob confirmed the money: the order is announced now, marked paid. Transfers were announced when placed. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderPaid(OrderPaid event) {
        Thread.ofVirtual().name("paid-order-" + event.reference()).start(() -> {
            try {
                if (paidOnPaymob(event.reference())) {
                    notifyOwner(event.reference());
                }
            } catch (RuntimeException e) {
                log.error("Paid order alert for {} failed: {}", event.reference(), e.getMessage());
            }
        });
    }

    /** Card, Paymob wallet or kiosk: paid on Paymob's page. */
    private boolean paidOnPaymob(String reference) {
        return jdbc.sql("select payment_method from orders where reference = :r").param("r", reference)
                .query(String.class).optional().map(PaymentMethods.PAYMOB::contains).orElse(false);
    }

    /** A customer cancelled (or took back a cancel) on their own: email and Telegram; WhatsApp is for new orders. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCustomerChangedOrder(CustomerChangedOrder event) {
        Thread.ofVirtual().name("order-change-" + event.reference()).start(() -> {
            try {
                Order order = load(event.reference());
                if (order == null) {
                    return;
                }
                Kind kind = event.cancelled() ? Kind.CANCELLED : Kind.RESTORED;
                try {
                    telegram.send((event.cancelled() ? "❌ " : "↩️ ") + "<b>" + kind.title + " " + StaffTelegram.html(order.reference())
                            + "</b>\n👤 " + StaffTelegram.html(order.customerName()) + " — " + money(order.total()) + " ج.م",
                            "افتح الطلب", "/admin/orders/" + order.reference());
                } catch (RuntimeException e) {
                    log.error("Telegram alert for {} failed: {}", event.reference(), e.getMessage());
                }
                List<Item> items = items(event.reference());
                for (String email : emails(settings.get("notifications"))) {
                    mailer.send(email(email, order, items, kind));
                }
            } catch (RuntimeException e) {
                log.error("Order change alert for {} failed: {}", event.reference(), e.getMessage());
            }
        });
    }

    enum Kind {
        NEW("طلب جديد", "#111"),
        CANCELLED("العميل لغى الطلب", "#9b1c1c"),
        RESTORED("العميل رجّع الطلب بعد ما لغاه", "#111");

        final String title;
        final String colour;

        Kind(String title, String colour) {
            this.title = title;
            this.colour = colour;
        }
    }

    void notifyOwner(String reference) {
        var config = settings.get("notifications");
        Order order = load(reference);
        if (order == null) {
            return;
        }
        // Each channel on its own: one failing must not stop the others.
        try {
            push.send(Kind.NEW.title + " " + order.reference() + (order.paid() ? " ✅ مدفوع" : ""),
                    clean(order.customerName()) + " — " + money(order.total()) + " ج.م — " + paymentLabel(order.paymentMethod()),
                    "/admin/orders/" + order.reference(), "order-" + order.reference());
        } catch (RuntimeException e) {
            log.error("Push alert for {} failed: {}", reference, e.getMessage());
        }
        List<Item> items = items(reference);
        try {
            telegram.send(telegramNewOrder(order, items), "افتح الطلب في الداشبورد", "/admin/orders/" + order.reference());
        } catch (RuntimeException e) {
            log.error("Telegram alert for {} failed: {}", reference, e.getMessage());
        }
        for (String email : emails(config)) {
            mailer.send(email(email, order, items, Kind.NEW));
        }
        if (whatsapp.configured()) {
            for (String phone : phones(config.path("whatsappTo").asText(""))) {
                whatsapp.sendTemplate(international(phone), List.of(order.reference(), clean(order.customerName()),
                        money(order.total()), paymentLabel(order.paymentMethod())));
            }
        }
    }

    /** A customer sent proof of an InstaPay or wallet transfer: someone should check the bank app. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTransferSubmitted(TransferSubmitted event) {
        Thread.ofVirtual().name("transfer-" + event.reference()).start(() -> {
            try {
                Order order = load(event.reference());
                if (order == null) {
                    return;
                }
                String what = event.withScreenshot() ? "صورة تحويل" : "رقم عملية تحويل";
                telegram.send("💸 <b>" + what + " للطلب " + StaffTelegram.html(order.reference()) + "</b>\n👤 "
                        + StaffTelegram.html(order.customerName()) + " — " + money(order.total()) + " ج.م — "
                        + paymentLabel(order.paymentMethod()) + "\nراجع الحساب وأكّد التحويل.",
                        "راجع التحويلات", "/admin/transfers");
                push.send("💸 " + what + " — " + order.reference(), clean(order.customerName()) + " — "
                        + money(order.total()) + " ج.م", "/admin/transfers", "transfer-" + order.reference());
            } catch (RuntimeException e) {
                log.error("Transfer alert for {} failed: {}", event.reference(), e.getMessage());
            }
        });
    }

    /** Telegram's HTML: bold title, customer, address, payment, total, then each item. */
    static String telegramNewOrder(Order o, List<Item> items) {
        StringBuilder text = new StringBuilder()
                .append("🛍 <b>طلب جديد ").append(StaffTelegram.html(o.reference())).append("</b>\n\n")
                .append("👤 ").append(StaffTelegram.html(o.customerName())).append(" — ").append(StaffTelegram.html(o.customerPhone())).append('\n')
                .append("📍 ").append(StaffTelegram.html(o.governorate())).append("، ").append(StaffTelegram.html(o.city()))
                .append("، ").append(StaffTelegram.html(o.address())).append('\n')
                .append("💳 ").append(paymentLabel(o.paymentMethod())).append(o.paid() ? " — <b>✅ مدفوع</b>" : "").append('\n')
                .append("💰 الإجمالي: <b>").append(money(o.total())).append(" ج.م</b>\n");
        if (!items.isEmpty()) {
            text.append('\n');
        }
        for (Item i : items) {
            text.append("• ").append(StaffTelegram.html(i.name())).append(" — ").append(StaffTelegram.html(i.colour()))
                    .append(" · ").append(StaffTelegram.html(i.size())).append(" × ").append(i.quantity()).append('\n');
        }
        String out = text.toString().trim();
        return out.length() > 3900 ? out.substring(0, 3900) + "…" : out; // Telegram's limit is 4096
    }

    /** The extra address from Settings, then every active owner and admin (unless "emailStaff" is off). */
    private Set<String> emails(com.fasterxml.jackson.databind.JsonNode config) {
        Set<String> emails = new LinkedHashSet<>();
        String extra = config.path("orderEmail").asText("").trim().toLowerCase(Locale.ROOT);
        if (!extra.isEmpty()) {
            emails.add(extra);
        }
        if (config.path("emailStaff").asBoolean(true)) {
            emails.addAll(jdbc.sql("""
                    select distinct u.email from users u
                    join user_roles ur on ur.user_id = u.id join roles r on r.id = ur.role_id
                    where r.code in ('OWNER', 'ADMIN') and u.status = 'ACTIVE' and u.email is not null
                    order by u.email""").query(String.class).list());
        }
        return emails;
    }

    /** "01012345678, 0111 222 3334" → each Egyptian mobile number once, at most five. */
    static List<String> phones(String value) {
        Set<String> phones = new LinkedHashSet<>();
        for (String part : (value == null ? "" : value).split("[,;\\r\\n]+")) {
            String phone = part.replaceAll("[\\s-]", "");
            if (phone.matches("01[0125]\\d{8}")) {
                phones.add(phone);
            }
        }
        return phones.stream().limit(5).toList();
    }

    private Order load(String reference) {
        Order order = jdbc.sql("""
                        select reference, customer_name, customer_phone, governorate_name_ar, city, address_line,
                               total, payment_method, payment_status = 'PAID'
                        from orders where reference = :r""")
                .param("r", reference)
                .query((rs, n) -> new Order(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getString(8), rs.getBoolean(9)))
                .optional().orElse(null);
        return order;
    }

    private List<Item> items(String reference) {
        return jdbc.sql("""
                        select coalesce(nullif(i.product_name_ar, ''), i.product_name),
                               coalesce(nullif(i.color_name_ar, ''), i.color_name), i.size_code, i.quantity
                        from order_items i join orders o on o.id = i.order_id where o.reference = :r order by i.id""")
                .param("r", reference)
                .query((rs, n) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4))).list();
    }

    Mailer.Message email(String to, Order o, List<Item> items, Kind kind) {
        String link = publicBaseUrl + "/admin/orders/" + o.reference();
        StringBuilder text = new StringBuilder()
                .append(kind.title).append(' ').append(o.reference()).append('\n')
                .append("العميل: ").append(o.customerName()).append(" — ").append(o.customerPhone()).append('\n')
                .append("العنوان: ").append(o.governorate()).append("، ").append(o.city()).append("، ").append(o.address()).append('\n')
                .append("الدفع: ").append(paymentLabel(o.paymentMethod())).append(o.paid() ? " — مدفوع ✅" : "").append('\n')
                .append("الإجمالي: ").append(money(o.total())).append(" ج.م\n\n");
        StringBuilder rows = new StringBuilder();
        for (Item i : items) {
            text.append("• ").append(i.name()).append(" — ").append(i.colour()).append(" · ").append(i.size())
                    .append(" × ").append(i.quantity()).append('\n');
            rows.append("<tr><td style=\"padding:6px 0;border-bottom:1px solid #eee\">").append(esc(i.name()))
                    .append("<br><span style=\"color:#6b675f;font-size:12px\">").append(esc(i.colour())).append(" · ")
                    .append(esc(i.size())).append("</span></td><td style=\"padding:6px 0;border-bottom:1px solid #eee;text-align:left\">× ")
                    .append(i.quantity()).append("</td></tr>");
        }
        text.append('\n').append(link);
        String html = """
                <!doctype html><html dir="rtl"><body style="margin:0;background:#f4f1ea;font-family:Arial,Helvetica,sans-serif;color:#111">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:24px 12px">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:520px;background:#fff;border:1px solid #e3ded3">
                <tr><td style="background:%s;color:#f4f1ea;padding:16px 24px;font-size:16px;font-weight:bold">%s %s</td></tr>
                <tr><td style="padding:20px 24px;font-size:14px;line-height:1.7">
                <p style="margin:0 0 4px;font-size:22px;font-weight:bold">%s ج.م</p>
                <p style="margin:0 0 16px;color:#6b675f">%s</p>
                <p style="margin:0"><b>%s</b> — <span dir="ltr">%s</span></p>
                <p style="margin:0 0 16px">%s، %s، %s</p>
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="font-size:14px">%s</table>
                <a href="%s" style="display:inline-block;margin-top:20px;background:#111;color:#fff;text-decoration:none;padding:12px 20px;font-size:13px;font-weight:bold">افتح الطلب في الداشبورد</a>
                </td></tr></table></td></tr></table></body></html>""".formatted(
                kind.colour, kind.title, esc(o.reference()), money(o.total()),
                esc(paymentLabel(o.paymentMethod()) + (o.paid() ? " — مدفوع ✅" : "")), esc(o.customerName()),
                esc(o.customerPhone()), esc(o.governorate()), esc(o.city()), esc(o.address()), rows, esc(link));
        return new Mailer.Message(to, kind.title + " " + o.reference() + " — " + money(o.total()) + " ج.م"
                + (o.paid() ? " — مدفوع ✅" : ""), text.toString(), html);
    }

    static String paymentLabel(String method) {
        return switch (method) {
            case "COD" -> "كاش عند الاستلام";
            case "INSTAPAY_MANUAL" -> "إنستاباي";
            case "VODAFONE_CASH_MANUAL" -> "محفظة إلكترونية";
            case "CARD" -> "كارت";
            case "WALLET" -> "محفظة (Paymob)";
            case "FAWRY" -> "فوري";
            default -> method;
        };
    }

    /** 01012345678 → 201012345678 (what WhatsApp expects). */
    static String international(String phone) {
        String digits = phone.replaceAll("\\D", "");
        return digits.startsWith("0") ? "2" + digits : digits;
    }

    /** 1060 → "1,060"; 2142.5 → "2,142.50". */
    static String money(BigDecimal amount) {
        boolean whole = amount.stripTrailingZeros().scale() <= 0;
        return new DecimalFormat(whole ? "#,##0" : "#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(amount);
    }

    /** WhatsApp template values may not hold line breaks, tabs or long runs of spaces. */
    static String clean(String value) {
        String v = value == null ? "" : value.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
        return v.length() > 60 ? v.substring(0, 60) : v;
    }

    private static String esc(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }
}
