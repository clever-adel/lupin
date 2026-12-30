import { useEffect, useState } from "react";
import { Link, useLocation } from "react-router";
import { useBag } from "~/features/bag/useBag";
import { useT } from "~/lib/i18n";
import { track } from "~/lib/pixel";
import { firstChoices, inStock, toLines, type SetOfferPieces, type SetPiece } from "~/lib/set-offer";
import type { FlashOffer } from "~/lib/types";
import { Countdown, useFlashOffers } from "./flash-offer";
import { ProductPhoto } from "./product";

/** Sets of pieces sold together for one price: choose each piece and its size, and add them all at once. */
export function SetOffers({ sets }: { sets: SetOfferPieces[] }) {
  const { t } = useT();
  const { hash } = useLocation();
  const offers = useFlashOffers();
  const shown = sets.flatMap(({ offerId, places }) => {
    const offer = offers.find((o) => o.id === offerId);
    return offer ? [{ offer, places }] : [];
  });
  useEffect(() => {
    if (hash === "#offers") document.getElementById("offers")?.scrollIntoView();
  }, [hash]);
  if (shown.length === 0) return null;
  return (
    <section id="offers" className="shell scroll-mt-28 pt-14" aria-labelledby="offers-title">
      <h2 id="offers-title" className="display mb-6 text-2xl md:text-3xl">{t("flash.several")}</h2>
      <ul className="grid grid-cols-1 gap-6 lg:grid-cols-3">
        {shown.map(({ offer, places }) => (
          <li key={`${offer.id}:${places.flat().map((p) => p.slug).join()}`}><SetCard offer={offer} places={places} /></li>
        ))}
      </ul>
    </section>
  );
}

function SetCard({ offer, places }: { offer: FlashOffer; places: SetPiece[][] }) {
  const { t, href, pick, money } = useT();
  const bag = useBag();
  const [chosen, setChosen] = useState(() => firstChoices(places));
  const [notice, setNotice] = useState<"added" | "sizes" | "sold" | "error" | null>(null);
  const [busy, setBusy] = useState(false);
  const pieces = places.map((place, i) => place.find((p) => p.slug === chosen[i]!.slug) ?? place[0]!);
  const regular = pieces.reduce((sum, p) => sum + (p.salePrice ?? p.price), 0);
  const soldOut = places.some((place) => !place.some(inStock));

  const choose = (at: number, choice: { slug: string; variantId: string }) => {
    setChosen((list) => list.map((c, i) => (i === at ? choice : c)));
    setNotice(null);
  };
  /** How many of a size the other places already took. */
  const taken = (at: number, id: number) => chosen.filter((c, i) => i !== at && c.variantId === String(id)).length;
  /** "Hoodie 1", "Hoodie 2": numbered only when the set has more than one place for the same kind. */
  const kind = (at: number) => {
    const name = (i: number) => pick(places[i]![0]!.category, "name");
    const same = places.map((_, i) => i).filter((i) => places[i]!.length > 1 && name(i) === name(at));
    return same.length > 1 ? `${name(at)} ${same.indexOf(at) + 1}` : name(at);
  };

  const add = async () => {
    if (chosen.some((c) => !c.variantId)) return setNotice("sizes");
    setBusy(true);
    try {
      const { skipped } = await bag.addMany(toLines(chosen));
      setNotice(skipped.length ? "sold" : "added");
      if (!skipped.length) {
        track("AddToCart", {
          content_ids: pieces.map((p) => String(p.id)), content_type: "product", value: offer.value, currency: "EGP",
          num_items: pieces.length,
        });
      }
    } catch {
      setNotice("error");
    } finally {
      setBusy(false);
    }
  };

  return (
    <article className="flex h-full min-w-0 flex-col border border-line bg-card p-4" data-set-offer>
      <div className="grid gap-2" style={{ gridTemplateColumns: `repeat(${pieces.length}, minmax(0, 1fr))` }}>
        {pieces.map((p, i) => (
          <Link key={i} to={href(`/product/${p.slug}`)}>
            <ProductPhoto key={p.slug} url={p.colors[0]?.imageUrl} alt={pick(p, "name")} sizes="(min-width: 1024px) 11vw, 30vw" className="aspect-[4/5] w-full" />
          </Link>
        ))}
      </div>
      <h3 className="mt-4 font-semibold">{pick(offer, "name")}</h3>
      <p className="mt-1 flex flex-wrap items-baseline gap-x-2">
        <span className="text-xl font-bold">{money(offer.value)}</span>
        {regular > offer.value && <s className="text-sm text-stone">{money(regular)}</s>}
      </p>
      <p className="mt-1 text-sm"><Countdown endsAt={offer.endsAt} /></p>
      <div className="mt-4 space-y-4">
        {places.map((place, at) => (
          <div key={at} data-set-place>
            {place.length > 1 && (
              <fieldset className="mb-2 min-w-0">
                <legend className="mb-2 text-sm font-semibold">{t("flash.choose", { name: kind(at) })}</legend>
                <div className="flex flex-wrap gap-2 p-1">
                  {place.map((p) => (
                    <label key={p.slug} className="relative w-14 shrink-0 cursor-pointer">
                      <input
                        type="radio"
                        name={`set-${offer.id}-${at}`}
                        className="peer sr-only"
                        aria-label={pick(p, "name")}
                        checked={p.slug === chosen[at]!.slug}
                        onChange={() => choose(at, { slug: p.slug, variantId: "" })}
                      />
                      <span className="block overflow-hidden border border-line peer-checked:outline-2 peer-checked:outline-ink peer-focus-visible:outline-2 peer-focus-visible:outline-gold">
                        <ProductPhoto url={p.colors[0]?.imageUrl} alt="" sizes="56px" className="aspect-[4/5] w-full" />
                      </span>
                    </label>
                  ))}
                </div>
              </fieldset>
            )}
            <label className="flex items-center justify-between gap-3 text-sm">
              <span className="min-w-0">{pick(pieces[at]!, "name")}</span>
              <select
                className="field w-32 shrink-0"
                value={chosen[at]!.variantId}
                onChange={(e) => choose(at, { slug: pieces[at]!.slug, variantId: e.currentTarget.value })}
              >
                <option value="">{t("product.size")}</option>
                {pieces[at]!.colors.flatMap((c) => c.variants.map((v) => (
                  <option key={v.id} value={v.id} disabled={!v.available || taken(at, v.id) >= v.maxQuantity}>
                    {pieces[at]!.colors.length > 1 ? `${pick(c, "name")} · ${v.sizeCode}` : v.sizeCode}
                  </option>
                )))}
              </select>
            </label>
          </div>
        ))}
      </div>
      <div className="mt-auto pt-4">
        <button type="button" className="btn btn-primary h-12 w-full" disabled={soldOut || busy} onClick={add}>
          {soldOut ? t("card.soldOut") : busy ? t("look.adding") : t("flash.addSet")}
        </button>
        <p role="status" aria-live="polite" className="mt-2 min-h-5 text-sm">
          {notice === "added" && (
            <>{t("flash.setAdded")} <Link to={href("/bag")} className="font-semibold underline">{t("product.viewBag")}</Link></>
          )}
          {notice === "sizes" && <span className="text-danger">{t("look.chooseSizes")}</span>}
          {notice === "sold" && <span className="text-danger">{t("flash.setIncomplete")}</span>}
          {notice === "error" && <span className="text-danger">{t("error.generic")}</span>}
        </p>
      </div>
    </article>
  );
}
