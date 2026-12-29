import { useEffect, useState } from "react";
import { Link, useRouteLoaderData } from "react-router";
import { timeLeft } from "~/lib/flash-offer";
import { useT } from "~/lib/i18n";
import type { FlashOffer, SiteContent } from "~/lib/types";

/** The short offers running now. Each disappears by itself when its time is up, without a page reload. */
export function useFlashOffers(): FlashOffer[] {
  const layout = useRouteLoaderData("routes/store/layout") as { site?: SiteContent } | undefined;
  const offers = layout?.site?.flashOffers ?? [];
  const [ended, setEnded] = useState<string[]>([]);
  const key = (o: FlashOffer) => `${o.id}@${o.endsAt}`;
  const all = offers.map(key).join();
  useEffect(() => {
    const timers = offers.map((o) =>
      setTimeout(() => setEnded((list) => [...list, key(o)]), Math.max(0, Date.parse(o.endsAt) - Date.now())));
    return () => timers.forEach(clearTimeout);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [all]);
  return offers.filter((o) => !ended.includes(key(o)));
}

/** Ticks only in the browser: the server's clock would not match the text React expects on load. */
export function Countdown({ endsAt }: { endsAt: string }) {
  const { t } = useT();
  const [now, setNow] = useState<number | null>(null);
  useEffect(() => {
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  return (
    <span className="whitespace-nowrap">
      {t("flash.endsIn")}{" "}
      <span dir="ltr" role="timer" className="inline-block min-w-[8ch] font-bold tabular-nums">
        {now === null ? "--:--:--" : timeLeft(endsAt, now)}
      </span>
    </span>
  );
}

/** The strip at the top of every store page while short offers run. */
export function FlashOfferBar() {
  const { t, href, pick, money } = useT();
  const offers = useFlashOffers();
  const first = offers[0];
  if (!first) return null;
  const one = offers.length === 1;
  const only = first.productSlugs?.length === 1 ? first.productSlugs[0] : null;
  const sets = offers.some((o) => o.type === "SET_PRICE");
  return (
    <div className="bg-gold text-ink" data-flash-offer>
      <Link
        to={href(sets ? "/" : one && only ? `/product/${only}` : "/shop") + (sets ? "#offers" : "")}
        className="shell flex flex-wrap items-center justify-center gap-x-4 gap-y-1 py-2.5 text-center text-sm"
      >
        <span className="font-bold">{one ? pick(first, "name") : t("flash.several")}</span>
        {one && first.minOrderValue > 0 && <span>{t("flash.minOrder", { amount: money(first.minOrderValue) })}</span>}
        <Countdown endsAt={first.endsAt} />
      </Link>
    </div>
  );
}
