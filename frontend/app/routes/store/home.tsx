import { Fragment, type CSSProperties } from "react";
import { Link, useRouteLoaderData } from "react-router";
import type { Route } from "./+types/home";
import type { loader as layoutLoader } from "./layout";
import { LookLineup } from "~/components/look";
import { ProductGrid, ProductPhoto } from "~/components/product";
import { SetOffers } from "~/components/set-offers";
import { HomeReviews } from "~/components/reviews";
import { apiGet } from "~/lib/api.server";
import { toLang, translate, useT } from "~/lib/i18n";
import { inStockFirst, setPiece, type SetOfferPieces } from "~/lib/set-offer";
import { absoluteUrl, DEFAULT_SHARE_IMAGE, layoutOrigin, RETURN_POLICY, seo } from "~/lib/seo";
import type { LookCard, LookDetail, Page, ProductCard, ProductDetail, SiteContent } from "~/lib/types";

export async function loader({ context }: Route.LoaderArgs) {
  const [collection, look, sets] = await Promise.all([
    apiGet<Page<ProductCard>>(context, "/api/v1/catalog/products?pageSize=8&sort=featured"),
    firstLook(context),
    setOffers(context),
  ]);
  return { collection, look, sets };
}

/** The running set offers with what can fill each place. A set with a place nothing can fill is left out. */
async function setOffers(context: Route.LoaderArgs["context"]): Promise<SetOfferPieces[]> {
  try {
    const site = await apiGet<SiteContent>(context, "/api/v1/content/site");
    const offers = (site.flashOffers ?? []).filter((o) => o.type === "SET_PRICE");
    const slugs = [...new Set(offers.flatMap((o) => o.productSlugs ?? []))].slice(0, 60);
    if (slugs.length === 0) return [];
    const details = await apiGet<ProductDetail[]>(
      context, `/api/v1/catalog/product-details?slugs=${slugs.map(encodeURIComponent).join(",")}`);
    const found = new Map(details.map((p) => [p.slug, setPiece(p)]));
    return offers.flatMap((o) => {
      const places = (o.setPieces ?? []).map((place) => inStockFirst(place.flatMap((slug) => found.get(slug) ?? [])));
      return places.length > 1 && places.every((place) => place.length > 0) ? [{ offerId: o.id, places }] : [];
    });
  } catch {
    return [];
  }
}

/** The first published look with the others for switching; the home page still renders without it. */
async function firstLook(context: Route.LoaderArgs["context"]) {
  try {
    const looks = await apiGet<LookCard[]>(context, "/api/v1/catalog/looks");
    if (looks.length === 0) return null;
    const detail = await apiGet<LookDetail>(context, `/api/v1/catalog/looks/${encodeURIComponent(looks[0]!.slug)}`);
    return { detail, looks };
  } catch {
    return null;
  }
}

export function meta({ params, matches, location }: Route.MetaArgs) {
  const lang = toLang(params.lang);
  const origin = layoutOrigin(matches);
  const site = (matches.find((m) => m?.id === "routes/store/layout")?.data as { site?: SiteContent } | undefined)?.site;
  // Only the owner's real profile links; the footer applies the same https-only rule.
  const profiles = [site?.contact.instagram, site?.contact.facebook, site?.contact.tiktok]
    .filter((url): url is string => !!url && /^https:\/\/[^\s]+$/.test(url));
  return [
    ...seo({
      origin,
      pathname: location.pathname,
      title: translate(lang, "seo.home.title"),
      description: translate(lang, "seo.home.description"),
    }),
    {
      "script:ld+json": {
        "@context": "https://schema.org",
        "@graph": [
          {
            "@type": "Organization",
            "@id": `${origin}/#organization`,
            name: "LUPIN.",
            url: `${origin}/`,
            logo: absoluteUrl(origin, DEFAULT_SHARE_IMAGE),
            ...(profiles.length ? { sameAs: profiles } : {}),
            ...(site?.contact.email ? { email: site.contact.email } : {}),
            ...(site?.contact.phone ? {
              contactPoint: {
                "@type": "ContactPoint",
                contactType: "customer service",
                telephone: site.contact.phone.startsWith("0") ? `+20${site.contact.phone.slice(1)}` : site.contact.phone,
                ...(site.contact.email ? { email: site.contact.email } : {}),
                areaServed: "EG",
                availableLanguage: ["en", "ar"],
              },
            } : {}),
            hasMerchantReturnPolicy: RETURN_POLICY,
          },
          {
            "@type": "WebSite",
            "@id": `${origin}/#website`,
            name: "LUPIN.",
            url: `${origin}/`,
            inLanguage: ["en", "ar"],
            publisher: { "@id": `${origin}/#organization` },
          },
        ],
      },
    },
  ];
}

export default function Home({ loaderData }: Route.ComponentProps) {
  const { t, href, pick } = useT();
  const layout = useRouteLoaderData<typeof layoutLoader>("routes/store/layout");
  const departments = layout?.departments ?? [];
  const campaign = layout?.site.hero;
  const products = loaderData.collection.items;
  const hero = products[0];
  const headline = (campaign && pick(campaign, "headline")) || t("brand.slogan");

  return (
    <>
      {/* Hero: the owner's campaign copy from the dashboard, or the brand lines while there is none. */}
      {/* Direction B: the page takes the photos' studio grey, so the model stands in the page itself. */}
      <section className="relative overflow-hidden bg-studio text-ink">
        <p
          aria-hidden="true"
          className="hero-backdrop display pointer-events-none absolute max-md:hidden inset-x-0 bottom-[3%] select-none whitespace-nowrap text-center text-[11vw] leading-none text-ink/[0.05]"
        >
          {t("brand.slogan")}
        </p>
        <div className="shell relative grid items-center gap-8 py-10 md:grid-cols-[1fr_minmax(0,24rem)_1fr] md:gap-10 md:py-16">
          <div>
            {campaign && pick(campaign, "label") && (
              <p data-enter className="label mb-4 text-stone">
                {pick(campaign, "label")}
              </p>
            )}
            <h1 className="display text-4xl md:text-5xl">
              {headline.split(" ").map((word, i) => (
                <Fragment key={i}>
                  {i > 0 && " "}
                  <span className="hero-word" style={{ "--i": i } as CSSProperties}>
                    {word}
                  </span>
                </Fragment>
              ))}
            </h1>
            {campaign && pick(campaign, "text") && (
              <p data-enter className="mt-5 max-w-xs text-stone" style={{ "--reveal-delay": "900ms" } as CSSProperties}>
                {pick(campaign, "text")}
              </p>
            )}
            {/* On phones the photo fills the first screen, so the way into the shop comes before it. */}
            <Link to={href("/shop")} className="btn btn-primary mt-6 md:hidden">
              {t("home.heroCta")}
            </Link>
          </div>
          {(campaign?.imageUrl || hero) && (
            <Link
              to={
                campaign?.imageUrl
                  ? href(campaign.productSlug ? `/product/${campaign.productSlug}` : "/shop")
                  : hero ? href(`/product/${hero.slug}`) : href("/shop")
              }
              data-enter="photo"
              style={{ "--reveal-delay": "150ms" } as CSSProperties}
              className="block overflow-hidden"
            >
              <ProductPhoto
                url={campaign?.imageUrl || hero?.colors[0]?.imageUrl}
                alt={campaign?.imageUrl || !hero ? headline : pick(hero, "name")}
                sizes="(min-width: 768px) 24rem, 90vw"
                eager
                className="aspect-[4/5] w-full"
              />
            </Link>
          )}
          <div data-enter className="md:text-end" style={{ "--reveal-delay": "1100ms" } as CSSProperties}>
            <p className="label text-stone">{t("brand.supporting")}</p>
            <Link to={href("/shop")} className="btn btn-outline mt-5 max-md:hidden">
              {t("home.heroCta")}
            </Link>
          </div>
        </div>
      </section>

      <SetOffers sets={loaderData.sets} />

      <section className="shell pt-14" aria-labelledby="departments-title">
        <h2 id="departments-title" className="sr-only">
          {t("home.departments")}
        </h2>
        {/* As many columns as visible departments, so hiding some never leaves empty space. */}
        <ul
          className="grid gap-3 md:grid-cols-[repeat(var(--n),minmax(0,1fr))]"
          style={{ "--n": Math.max(departments.length, 1) } as CSSProperties}
        >
          {departments.map((d, i) => {
            const name = pick(d, "name");
            const live = d.status === "ACTIVE";
            const body = (
              <div className="relative flex aspect-[3/2] flex-col justify-end md:aspect-auto md:h-64 overflow-hidden bg-ink p-5 text-bone">
                <span
                  aria-hidden="true"
                  className="display pointer-events-none absolute -top-2 start-3 text-6xl text-transparent opacity-40 [-webkit-text-stroke:1px_var(--color-bone)]"
                >
                  {name}
                </span>
                <span className="display text-lg">{name}</span>
                <span className="mt-1 flex items-center justify-between text-xs text-bone/70">
                  <span>{live ? t("home.styles", { count: d.productCount }) : t("home.comingSoon")}</span>
                  <span className="label border-b border-bone/60 pb-0.5 text-bone">
                    {live ? t("home.shop", { name }) : t("home.comingSoon")}
                  </span>
                </span>
              </div>
            );
            return (
              <li key={d.slug} data-reveal style={{ "--reveal-delay": `${i * 110}ms` } as CSSProperties}>
                {live ? (
                  <Link to={href(`/shop/${d.slug}`)} className="block">
                    {body}
                  </Link>
                ) : (
                  body
                )}
              </li>
            );
          })}
        </ul>
      </section>

      {loaderData.look && <HomeLook first={loaderData.look.detail} looks={loaderData.look.looks} />}

      <section className="shell pt-16" aria-labelledby="collection-title">
        <div data-reveal className="mb-8 flex items-end justify-between gap-4">
          <div>
            <p className="label text-stone">{t("home.newIn")}</p>
            <h2 id="collection-title" className="display mt-2 text-2xl md:text-3xl">
              {t("home.collection")}
            </h2>
          </div>
          {products.length > 0 && (
            <Link to={href("/shop")} className="btn btn-outline">
              {t("home.viewAll")}
            </Link>
          )}
        </div>
        {products.length > 0 ? <ProductGrid products={products} /> : <p className="text-stone">{t("home.empty")}</p>}
      </section>

      <HomeReviews />
    </>
  );
}

/** Try the look on the home page: the models side by side; choosing one opens its pieces here. */
function HomeLook({ first, looks }: { first: LookDetail; looks: LookCard[] }) {
  const { t } = useT();
  return (
    <section className="shell mt-20" aria-label={t("look.tryTitle")}>
      <LookLineup looks={looks} initial={first} />
    </section>
  );
}
