import { verificationCode } from "~/lib/verification";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useId, useState, type ReactNode } from "react";
import { useOutletContext } from "react-router";
import type { AdminContext } from "./layout";
import { PushAlertsPanel } from "~/features/admin/push-panel";
import { TelegramPanel } from "~/features/admin/telegram-panel";
import { errorText, PAYMENT_LABEL, type AdminDeliveryOption, type GovernorateFee } from "~/features/admin/shared";
import { api, deleteUploadedImage, uploadImages } from "~/lib/http";
import type { Governorate, PaymentMethod, SiteContent } from "~/lib/types";

type Settings = Record<string, Record<string, unknown>>;
const METHODS: PaymentMethod[] = ["COD", "INSTAPAY_MANUAL", "VODAFONE_CASH_MANUAL", "CARD", "WALLET", "FAWRY"];

/** Why a switched-on method still is not offered to customers. */
const MISSING: Partial<Record<PaymentMethod, string>> = {
  INSTAPAY_MANUAL: "the InstaPay address is missing",
  VODAFONE_CASH_MANUAL: "the wallet number is missing",
};

function Section({ title, hint, children }: { title: string; hint?: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="border border-line bg-card p-5">
      <h2 id={id} className="font-semibold">{title}</h2>
      {hint && <p className="mt-1 text-sm text-stone">{hint}</p>}
      <div className="mt-4">{children}</div>
    </section>
  );
}

function SaveRow({ pending, error, saved, disabled }: { pending: boolean; error: unknown; saved: boolean; disabled?: boolean }) {
  return (
    <div className="mt-4 flex flex-wrap items-center gap-3">
      <button type="submit" className="btn btn-primary" disabled={pending || disabled}>{pending ? "Saving…" : "Save"}</button>
      {saved && <span role="status" className="text-sm">Saved.</span>}
      {error ? <span role="alert" className="text-sm text-danger">{errorText(error)}</span> : null}
    </div>
  );
}

/** Saves a few fields of one settings row; the server refuses unknown fields and wrong kinds of value. */
function useSaveSetting(key: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: Record<string, unknown>) => api("PUT", `/api/v1/admin/settings/${key}`, body),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ["admin", "settings"] });
      client.invalidateQueries({ queryKey: ["site"] });
    },
  });
}

function DeliveryOptionForm({ option, governorates }: { option: AdminDeliveryOption | null; governorates: Governorate[] }) {
  const client = useQueryClient();
  const [nameEn, setNameEn] = useState(option?.nameEn ?? "");
  const [nameAr, setNameAr] = useState(option?.nameAr ?? "");
  const [estimateEn, setEstimateEn] = useState(option?.estimateEn ?? "");
  const [estimateAr, setEstimateAr] = useState(option?.estimateAr ?? "");
  const [fee, setFee] = useState(option ? String(option.fee) : "");
  const [active, setActive] = useState(option?.active ?? false);
  const [limited, setLimited] = useState<GovernorateFee[]>(option?.governorates ?? []);
  const uid = option?.id ?? "new";

  const save = useMutation({
    mutationFn: () => {
      const body = {
        type: option?.type ?? "STANDARD",
        nameEn, nameAr, estimateEn, estimateAr,
        fee: Number(fee),
        active,
        sortOrder: option?.sortOrder ?? 99,
        governorates: limited,
      };
      return option
        ? api("PUT", `/api/v1/admin/delivery/options/${option.id}`, body)
        : api("POST", "/api/v1/admin/delivery/options", body);
    },
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ["admin", "delivery"] });
      if (!option) {
        setNameEn(""); setNameAr(""); setEstimateEn(""); setEstimateAr(""); setFee(""); setActive(false); setLimited([]);
      }
    },
  });
  const feeOk = fee.trim() !== "" && Number(fee) >= 0;
  const toggle = (id: number) =>
    setLimited((list) => (list.some((g) => g.governorateId === id) ? list.filter((g) => g.governorateId !== id) : [...list, { governorateId: id }]));
  const setOverride = (id: number, value: string) =>
    setLimited((list) => list.map((g) => (g.governorateId === id ? { governorateId: id, feeOverride: value.trim() === "" ? null : Number(value) } : g)));

  return (
    <form
      className="border-t border-line py-4 first:border-0 first:pt-0"
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate();
      }}
    >
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
        <div>
          <label htmlFor={`en-${uid}`} className="mb-1 block text-xs font-medium">Name (English)</label>
          <input id={`en-${uid}`} className="field" required maxLength={80} value={nameEn} onChange={(e) => setNameEn(e.target.value)} />
        </div>
        <div>
          <label htmlFor={`ar-${uid}`} className="mb-1 block text-xs font-medium">Name (Arabic)</label>
          <input id={`ar-${uid}`} className="field" dir="rtl" required maxLength={80} value={nameAr} onChange={(e) => setNameAr(e.target.value)} />
        </div>
        <div>
          <label htmlFor={`een-${uid}`} className="mb-1 block text-xs font-medium">Delivery time (English)</label>
          <input id={`een-${uid}`} className="field" maxLength={80} value={estimateEn} onChange={(e) => setEstimateEn(e.target.value)} />
        </div>
        <div>
          <label htmlFor={`ear-${uid}`} className="mb-1 block text-xs font-medium">Delivery time (Arabic)</label>
          <input id={`ear-${uid}`} className="field" dir="rtl" maxLength={80} value={estimateAr} onChange={(e) => setEstimateAr(e.target.value)} />
        </div>
        <div>
          <label htmlFor={`fee-${uid}`} className="mb-1 block text-xs font-medium">Fee (EGP)</label>
          <input id={`fee-${uid}`} className="field" inputMode="decimal" required value={fee} onChange={(e) => setFee(e.target.value)} />
        </div>
      </div>

      <details className="mt-3 text-sm">
        <summary className="cursor-pointer">
          {limited.length === 0 ? "Offered in every governorate at this fee" : `Offered in ${limited.length} governorate(s) only`}
        </summary>
        <p className="mt-2 text-xs text-stone">
          Tick governorates to offer this option only there. Leave all unticked to offer it everywhere. A fee next
          to a ticked governorate replaces the fee above for that governorate.
        </p>
        <ul className="mt-2 grid gap-x-6 gap-y-1 sm:grid-cols-2 lg:grid-cols-3">
          {governorates.map((g) => {
            const chosen = limited.find((x) => x.governorateId === g.id);
            return (
              <li key={g.id} className="flex items-center gap-2">
                <input id={`g-${uid}-${g.id}`} type="checkbox" className="accent-ink" checked={Boolean(chosen)} onChange={() => toggle(g.id)} />
                <label htmlFor={`g-${uid}-${g.id}`} className="flex-1">{g.nameEn}</label>
                {chosen && (
                  <input
                    aria-label={`Fee in ${g.nameEn}`}
                    className="field h-8 w-20"
                    inputMode="decimal"
                    placeholder="same"
                    value={chosen.feeOverride ?? ""}
                    onChange={(e) => setOverride(g.id, e.target.value)}
                  />
                )}
              </li>
            );
          })}
        </ul>
      </details>

      <div className="mt-3 flex flex-wrap items-center gap-4">
        <label className="flex items-center gap-2 text-sm">
          <input type="checkbox" className="accent-ink" checked={active} onChange={(e) => setActive(e.target.checked)} />
          Shown to customers
        </label>
        <button type="submit" className="btn btn-outline" disabled={save.isPending || !feeOk}>
          {save.isPending ? "Saving…" : option ? "Save" : "Add delivery option"}
        </button>
        {save.isSuccess && <span role="status" className="text-sm">Saved.</span>}
        {save.isError && <span role="alert" className="text-sm text-danger">{errorText(save.error)}</span>}
      </div>
    </form>
  );
}

/** The QR image InstaPay gives you. Saved as soon as it is chosen; the replaced file is removed from storage. */
function InstapayQr({ value }: { value: Record<string, unknown> }) {
  const client = useQueryClient();
  const current = typeof value.instapayQrUrl === "string" ? value.instapayQrUrl : "";
  const currentId = typeof value.instapayQrPublicId === "string" ? value.instapayQrPublicId : "";
  const [error, setError] = useState("");
  const replace = useMutation({
    mutationFn: async (file: File | null) => {
      let next = { instapayQrUrl: "", instapayQrPublicId: "" };
      if (file) {
        const [uploaded] = await uploadImages([file]);
        if (!uploaded) throw new Error("Could not upload the QR image.");
        next = { instapayQrUrl: uploaded.url, instapayQrPublicId: uploaded.publicId };
      }
      try {
        await api("PUT", "/api/v1/admin/settings/payment_methods", next);
      } catch (e) {
        if (next.instapayQrPublicId) await deleteUploadedImage(next.instapayQrPublicId).catch(() => undefined);
        throw e;
      }
      if (currentId) await deleteUploadedImage(currentId).catch(() => undefined);
    },
    onMutate: () => setError(""),
    onError: (e) => setError(e instanceof Error ? e.message : errorText(e)),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ["admin", "settings"] });
      client.invalidateQueries({ queryKey: ["site"] });
    },
  });
  return (
    <div>
      <span className="mb-1 block text-xs font-medium">InstaPay QR image (optional)</span>
      <div className="flex items-center gap-3">
        {current ? (
          <img src={current} alt="Current InstaPay QR" className="h-16 w-16 border border-line bg-white object-contain" />
        ) : (
          <span className="grid h-16 w-16 place-items-center border border-dashed border-line text-[10px] text-stone">No QR</span>
        )}
        <label className={`cursor-pointer text-sm underline ${replace.isPending ? "pointer-events-none opacity-50" : ""}`}>
          {replace.isPending ? "Saving…" : current ? "Change" : "Upload"}
          <input
            type="file"
            accept="image/jpeg,image/png,image/webp"
            className="sr-only"
            onChange={(e) => {
              const file = e.target.files?.[0];
              e.target.value = "";
              if (file) replace.mutate(file);
            }}
          />
        </label>
        {current && (
          <button type="button" className="cursor-pointer text-sm underline" disabled={replace.isPending} onClick={() => replace.mutate(null)}>
            Remove
          </button>
        )}
      </div>
      {error && <p role="alert" className="mt-1 text-xs text-danger">{error}</p>}
    </div>
  );
}

function PaymentForm({ value, isOwner }: { value: Record<string, unknown>; isOwner: boolean }) {
  const save = useSaveSetting("payment_methods");
  const [on, setOn] = useState<Record<string, boolean>>(Object.fromEntries(METHODS.map((m) => [m, value[m] === true])));
  const [handle, setHandle] = useState(String(value.instapayHandle ?? ""));
  const [noteEn, setNoteEn] = useState(String(value.instapayInstructionsEn ?? ""));
  const [noteAr, setNoteAr] = useState(String(value.instapayInstructionsAr ?? ""));
  const [link, setLink] = useState(String(value.instapayLink ?? ""));
  const [vfNumber, setVfNumber] = useState(String(value.vodafoneCashNumber ?? ""));
  const [vfEn, setVfEn] = useState(String(value.vodafoneCashInstructionsEn ?? ""));
  const [vfAr, setVfAr] = useState(String(value.vodafoneCashInstructionsAr ?? ""));
  // What customers really get: a switch is not enough if Paymob keys or the InstaPay address are missing.
  const site = useQuery({ queryKey: ["site"], queryFn: () => api<SiteContent>("GET", "/api/v1/content/site") });

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate({
          ...on,
          instapayHandle: handle.trim(),
          instapayInstructionsEn: noteEn,
          instapayInstructionsAr: noteAr,
          instapayLink: link.trim(),
          vodafoneCashNumber: vfNumber.replace(/[\s-]/g, ""),
          vodafoneCashInstructionsEn: vfEn,
          vodafoneCashInstructionsAr: vfAr,
        });
      }}
    >
      <fieldset disabled={!isOwner} className="space-y-2">
        <legend className="sr-only">Payment methods</legend>
        {METHODS.map((m) => {
          const live = site.data?.paymentMethods[m];
          return (
            <label key={m} className="flex flex-wrap items-center gap-2 text-sm">
              <input type="checkbox" className="accent-ink" checked={on[m] ?? false} onChange={(e) => setOn({ ...on, [m]: e.target.checked })} />
              <span className="font-medium">{PAYMENT_LABEL[m]}</span>
              {value[m] === true && live === false && (
                <span className="text-xs text-danger">
                  switched on, but customers cannot use it: {MISSING[m] ?? "Paymob is not set up on the server"}
                </span>
              )}
              {live === true && <span className="text-xs text-stone">customers can use it</span>}
            </label>
          );
        })}
        <div className="grid gap-3 pt-3 sm:grid-cols-3">
          <div>
            <label htmlFor="ip-handle" className="mb-1 block text-xs font-medium">InstaPay address customers send money to</label>
            <input id="ip-handle" className="field" dir="ltr" maxLength={100} value={handle} onChange={(e) => setHandle(e.target.value)} />
          </div>
          <div>
            <label htmlFor="ip-en" className="mb-1 block text-xs font-medium">Transfer instructions (English)</label>
            <input id="ip-en" className="field" maxLength={500} value={noteEn} onChange={(e) => setNoteEn(e.target.value)} />
          </div>
          <div>
            <label htmlFor="ip-ar" className="mb-1 block text-xs font-medium">Transfer instructions (Arabic)</label>
            <input id="ip-ar" className="field" dir="rtl" maxLength={500} value={noteAr} onChange={(e) => setNoteAr(e.target.value)} />
          </div>
        </div>
        <div className="grid gap-3 pt-3 sm:grid-cols-3">
          <div className="sm:col-span-2">
            <label htmlFor="ip-link" className="mb-1 block text-xs font-medium">
              InstaPay payment link (optional, from InstaPay’s “Share” — starts with https://ipn.eg/S/)
            </label>
            <input id="ip-link" className="field" dir="ltr" maxLength={200} placeholder="https://ipn.eg/S/…" value={link} onChange={(e) => setLink(e.target.value)} />
          </div>
          <InstapayQr value={value} />
        </div>
        <div className="grid gap-3 pt-3 sm:grid-cols-3">
          <div>
            <label htmlFor="vf-number" className="mb-1 block text-xs font-medium">Wallet number customers send money to (any wallet: Vodafone, e&, Orange…)</label>
            <input id="vf-number" className="field" dir="ltr" inputMode="tel" maxLength={20} placeholder="01012345678" value={vfNumber} onChange={(e) => setVfNumber(e.target.value)} />
          </div>
          <div>
            <label htmlFor="vf-en" className="mb-1 block text-xs font-medium">Wallet instructions (English)</label>
            <input id="vf-en" className="field" maxLength={500} value={vfEn} onChange={(e) => setVfEn(e.target.value)} />
          </div>
          <div>
            <label htmlFor="vf-ar" className="mb-1 block text-xs font-medium">Wallet instructions (Arabic)</label>
            <input id="vf-ar" className="field" dir="rtl" maxLength={500} value={vfAr} onChange={(e) => setVfAr(e.target.value)} />
          </div>
        </div>
      </fieldset>
      {isOwner ? (
        <SaveRow pending={save.isPending} error={save.error} saved={save.isSuccess} />
      ) : (
        <p className="mt-4 text-sm text-stone">Only the owner can change payment settings.</p>
      )}
    </form>
  );
}

function CheckoutForm({ value, isOwner }: { value: Record<string, unknown>; isOwner: boolean }) {
  const save = useSaveSetting("checkout");
  const [threshold, setThreshold] = useState(value.freeDeliveryThreshold == null ? "" : String(value.freeDeliveryThreshold));
  const [undo, setUndo] = useState(String(value.cancelUndoMinutes ?? 30));
  const [unpaid, setUnpaid] = useState(String(value.unpaidOrderMinutes ?? 60));
  const [codMax, setCodMax] = useState(value.codMaxTotal == null ? "" : String(value.codMaxTotal));
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate({
          freeDeliveryThreshold: threshold.trim() === "" ? null : Number(threshold),
          cancelUndoMinutes: Number(undo),
          unpaidOrderMinutes: Number(unpaid),
          codMaxTotal: codMax.trim() === "" ? null : Number(codMax),
        });
      }}
    >
      <fieldset disabled={!isOwner} className="grid gap-3 sm:grid-cols-3">
        <div>
          <label htmlFor="threshold" className="mb-1 block text-xs font-medium">Free delivery from (EGP, empty = never)</label>
          <input id="threshold" className="field" inputMode="decimal" value={threshold} onChange={(e) => setThreshold(e.target.value)} />
        </div>
        <div>
          <label htmlFor="undo" className="mb-1 block text-xs font-medium">Minutes a customer can undo a cancel</label>
          <input id="undo" className="field" inputMode="numeric" value={undo} onChange={(e) => setUndo(e.target.value)} />
        </div>
        <div>
          <label htmlFor="unpaid" className="mb-1 block text-xs font-medium">Minutes before an unpaid online order is cancelled</label>
          <input id="unpaid" className="field" inputMode="numeric" value={unpaid} onChange={(e) => setUnpaid(e.target.value)} />
        </div>
        <div>
          <label htmlFor="cod-max" className="mb-1 block text-xs font-medium">Cash on delivery up to (EGP, empty = any amount)</label>
          <input id="cod-max" className="field" inputMode="decimal" value={codMax} onChange={(e) => setCodMax(e.target.value)} />
        </div>
      </fieldset>
      {isOwner ? (
        <SaveRow pending={save.isPending} error={save.error} saved={save.isSuccess} />
      ) : (
        <p className="mt-4 text-sm text-stone">Only the owner can change these.</p>
      )}
    </form>
  );
}

function NotificationsForm({ value, isOwner }: { value: Record<string, unknown>; isOwner: boolean }) {
  const save = useSaveSetting("notifications");
  const [emailStaff, setEmailStaff] = useState(value.emailStaff !== false);
  const [email, setEmail] = useState(String(value.orderEmail ?? ""));
  // Saved as "01012345678,01112223334"; shown one number per line.
  const [phones, setPhones] = useState(String(value.whatsappTo ?? "").split(/[,;\n]+/).filter(Boolean).join("\n"));
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const numbers = phones.split(/[,;\n]+/).map((p) => p.replace(/[\s-]/g, "")).filter(Boolean);
        save.mutate({ emailStaff, orderEmail: email.trim(), whatsappTo: numbers.join(",") });
      }}
    >
      <fieldset disabled={!isOwner} className="grid gap-4 sm:grid-cols-2">
        <label className="flex items-start gap-2 text-sm sm:col-span-2">
          <input type="checkbox" className="mt-1" checked={emailStaff} onChange={(e) => setEmailStaff(e.target.checked)} />
          <span>
            Email every owner and admin account
            <span className="block text-xs text-stone">Each staff member gets the order on the email they sign in with (Staff page).</span>
          </span>
        </label>
        <div>
          <label htmlFor="alert-email" className="mb-1 block text-xs font-medium">Extra email for new orders (empty = none)</label>
          <input id="alert-email" className="field" type="email" dir="ltr" autoComplete="off" value={email} onChange={(e) => setEmail(e.target.value)} />
          <p className="mt-1 text-xs text-stone">Sent through Resend; works once RESEND_API_KEY is set on the server.</p>
        </div>
        <div>
          <label htmlFor="alert-phone" className="mb-1 block text-xs font-medium">WhatsApp numbers for new orders, one per line (up to 5)</label>
          <textarea id="alert-phone" className="field min-h-[5.5rem]" inputMode="tel" dir="ltr" placeholder={"01012345678\n01112223334"} value={phones} onChange={(e) => setPhones(e.target.value)} />
          <p className="mt-1 text-xs text-stone">Works once the WhatsApp Cloud API keys are set on the server.</p>
        </div>
      </fieldset>
      {isOwner ? (
        <SaveRow pending={save.isPending} error={save.error} saved={save.isSuccess} />
      ) : (
        <p className="mt-4 text-sm text-stone">Only the owner can change these.</p>
      )}
    </form>
  );
}

function TrackingForm({ value, isOwner }: { value: Record<string, unknown>; isOwner: boolean }) {
  const save = useSaveSetting("tracking");
  const [pixel, setPixel] = useState(String(value.metaPixelId ?? ""));
  const [tiktok, setTiktok] = useState(String(value.tiktokPixelId ?? ""));
  const [ga4, setGa4] = useState(String(value.ga4MeasurementId ?? ""));
  const [metaDomain, setMetaDomain] = useState(String(value.metaDomainVerification ?? ""));
  const [googleSite, setGoogleSite] = useState(String(value.googleSiteVerification ?? ""));
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate({
          metaPixelId: pixel.replace(/\s/g, ""),
          tiktokPixelId: tiktok.replace(/\s/g, "").toUpperCase(),
          ga4MeasurementId: ga4.replace(/\s/g, "").toUpperCase(),
          metaDomainVerification: verificationCode(metaDomain),
          googleSiteVerification: verificationCode(googleSite),
        });
      }}
    >
      <fieldset disabled={!isOwner} className="max-w-sm space-y-3">
        <div>
          <label htmlFor="pixel" className="mb-1 block text-xs font-medium">Meta Pixel ID (empty = off)</label>
          <input id="pixel" className="field" inputMode="numeric" dir="ltr" placeholder="123456789012345" value={pixel}
            onChange={(e) => setPixel(e.target.value)} />
        </div>
        <div>
          <label htmlFor="tiktok-pixel" className="mb-1 block text-xs font-medium">TikTok Pixel ID (empty = off)</label>
          <input id="tiktok-pixel" className="field" dir="ltr" placeholder="C4ABCDEF1234567890AB" value={tiktok}
            onChange={(e) => setTiktok(e.target.value)} />
        </div>
        <div>
          <label htmlFor="ga4" className="mb-1 block text-xs font-medium">Google Analytics 4 Measurement ID (empty = off)</label>
          <input id="ga4" className="field" dir="ltr" placeholder="G-ABC123XYZ" value={ga4}
            onChange={(e) => setGa4(e.target.value)} />
        </div>
        <div>
          <label htmlFor="meta-domain" className="mb-1 block text-xs font-medium">Meta domain verification code (empty = none)</label>
          <input id="meta-domain" className="field" dir="ltr" placeholder="abc123def456ghi789" value={metaDomain}
            onChange={(e) => setMetaDomain(e.target.value)} />
        </div>
        <div>
          <label htmlFor="google-site" className="mb-1 block text-xs font-medium">Google Search Console verification code (empty = none)</label>
          <input id="google-site" className="field" dir="ltr" placeholder="Abc123_dEf456-ghi" value={googleSite}
            onChange={(e) => setGoogleSite(e.target.value)} />
        </div>
      </fieldset>
      <ol className="ms-5 mt-3 list-decimal space-y-1 text-sm text-stone">
        <li>In Meta Events Manager, create a Pixel (Data sources → Connect data → Web) and copy its ID here.</li>
        <li>For orders blocked by ad blockers: in the same Pixel, Settings → Conversions API → Generate access token, and save it on Render as <code>META_CAPI_TOKEN</code>.</li>
        <li>TikTok: in TikTok Ads Manager, Tools → Events → Web events → Set up web events → Manually install, and copy the Pixel ID (letters and digits). For orders blocked by ad blockers: in the same Pixel, Settings → Events API → Generate access token, and save it on Render as <code>TIKTOK_EVENTS_TOKEN</code>.</li>
        <li>Google Analytics: Admin → Data streams → Web → copy the Measurement ID (starts with G-). In the stream, turn off "Page changes based on browser history events" in Enhanced measurement, so a page is not counted twice.</li>
        <li>Meta domain: Business settings → Brand safety → Domains → add lupinwear.store → Meta-tag verification; paste the tag (or the code inside it) above, save, then press Verify in Meta.</li>
        <li>Google Search Console: add the property https://lupinwear.store → HTML tag; paste the tag above, save, then press Verify.</li>
        <li>The site then reports page views, product views, add to bag, checkout, WhatsApp taps and each order to every platform that has an ID, so ads can find buyers.</li>
      </ol>
      {isOwner ? (
        <SaveRow pending={save.isPending} error={save.error} saved={save.isSuccess} />
      ) : (
        <p className="mt-4 text-sm text-stone">Only the owner can change this.</p>
      )}
    </form>
  );
}

function AnnouncementForm({ value }: { value: Record<string, unknown> }) {
  const save = useSaveSetting("announcement");
  const lines = (v: unknown) => (Array.isArray(v) ? v.join("\n") : "");
  const [en, setEn] = useState(lines(value.itemsEn));
  const [ar, setAr] = useState(lines(value.itemsAr));
  const split = (text: string) => text.split("\n").map((s) => s.trim()).filter(Boolean);
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate({ itemsEn: split(en), itemsAr: split(ar) });
      }}
    >
      <div className="grid gap-3 sm:grid-cols-2">
        <div>
          <label htmlFor="ann-en" className="mb-1 block text-xs font-medium">English, one message per line</label>
          <textarea id="ann-en" className="field h-24 py-2" value={en} onChange={(e) => setEn(e.target.value)} />
        </div>
        <div>
          <label htmlFor="ann-ar" className="mb-1 block text-xs font-medium">Arabic, one message per line</label>
          <textarea id="ann-ar" className="field h-24 py-2" dir="rtl" value={ar} onChange={(e) => setAr(e.target.value)} />
        </div>
      </div>
      <SaveRow pending={save.isPending} error={save.error} saved={save.isSuccess} />
    </form>
  );
}

export default function AdminSettings() {
  const { isOwner } = useOutletContext<AdminContext>();
  const settings = useQuery({ queryKey: ["admin", "settings"], queryFn: () => api<Settings>("GET", "/api/v1/admin/settings") });
  const delivery = useQuery({
    queryKey: ["admin", "delivery"],
    queryFn: () => api<AdminDeliveryOption[]>("GET", "/api/v1/admin/delivery/options"),
  });
  const governorates = useQuery({
    queryKey: ["governorates"],
    queryFn: () => api<Governorate[]>("GET", "/api/v1/delivery/governorates"),
    staleTime: 3_600_000,
  });

  if (settings.isError || delivery.isError || governorates.isError) {
    return <p className="text-danger" role="alert">Could not load settings.</p>;
  }
  if (!settings.data || !delivery.data || !governorates.data) {
    return <p className="text-stone" aria-busy="true">Loading…</p>;
  }

  return (
    <div className="max-w-5xl space-y-6">
      <h1 className="display text-2xl">Settings</h1>

      <Section title="Delivery options and fees" hint="Customers choose one of these at checkout. Every change is recorded with your name.">
        {delivery.data.map((option) => (
          <DeliveryOptionForm key={option.id} option={option} governorates={governorates.data} />
        ))}
        <h3 className="border-t border-line pt-4 text-sm font-semibold">Add a delivery option</h3>
        <div className="mt-3">
          <DeliveryOptionForm option={null} governorates={governorates.data} />
        </div>
      </Section>

      <Section title="Payment methods" hint="Decides how customers can pay and where transfers are sent.">
        <PaymentForm value={settings.data.payment_methods ?? {}} isOwner={isOwner} />
      </Section>

      <Section
        title="New order alerts"
        hint="Each new order is sent with the customer, address, items and total. Phone notifications work even when the dashboard is closed; “Turn on order alerts” at the top plays a sound while it is open."
      >
        <NotificationsForm value={settings.data.notifications ?? {}} isOwner={isOwner} />
        <TelegramPanel />
        <PushAlertsPanel />
      </Section>

      <Section title="Ads tracking" hint="Tells Meta (Facebook and Instagram ads) what shoppers do, so ads reach people who buy.">
        <TrackingForm value={settings.data.tracking ?? {}} isOwner={isOwner} />
      </Section>

      <Section title="Checkout rules">
        <CheckoutForm value={settings.data.checkout ?? {}} isOwner={isOwner} />
      </Section>

      <Section title="Announcement bar" hint="Short messages shown in a bar above the store’s header, in English and Arabic. Leave empty to hide the bar.">
        <AnnouncementForm value={settings.data.announcement ?? {}} />
      </Section>
    </div>
  );
}
