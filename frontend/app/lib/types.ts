// Mirrors the backend DTOs in store.lupinwear.catalog.api.CatalogDtos and auth.api.AuthDtos.

export type Lang = "en" | "ar";

export interface Category {
  slug: string;
  nameEn: string;
  nameAr: string;
  parentSlug?: string;
}

export interface Department {
  slug: string;
  nameEn: string;
  nameAr: string;
  status: "ACTIVE" | "COMING_SOON";
  productCount: number;
  categories: Category[];
}

export interface ColorDot {
  nameEn: string;
  nameAr: string;
  hex: string;
  imageUrl?: string;
  /** The colour's second photo, shown while the card is pointed at. */
  hoverImageUrl?: string;
}

/** The label on a product photo. CUSTOM shows the owner's own text (badgeEn / badgeAr). */
export type Badge = "NEW" | "BESTSELLER" | "SALE" | "CUSTOM";

export interface ProductCard {
  slug: string;
  nameEn: string;
  nameAr: string;
  categoryEn: string;
  categoryAr: string;
  price: number;
  salePrice?: number;
  discountPercent?: number;
  badge?: Badge;
  badgeEn?: string;
  badgeAr?: string;
  inStock: boolean;
  /** Exactly one piece left across every colour and size. */
  lastPiece?: boolean;
  colors: ColorDot[];
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

export interface ProductImage {
  url: string;
  altEn: string;
  altAr: string;
  width?: number;
  height?: number;
}

export interface Variant {
  id: number;
  sizeCode: string;
  available: boolean;
  maxQuantity: number;
}

export interface ProductColor {
  id: number;
  nameEn: string;
  nameAr: string;
  hex: string;
  main: boolean;
  images: ProductImage[];
  variants: Variant[];
}

export interface Crumb {
  slug: string;
  nameEn: string;
  nameAr: string;
}

export interface ProductDetail {
  id: number;
  slug: string;
  nameEn: string;
  nameAr: string;
  descriptionEn: string;
  descriptionAr: string;
  fabricEn: string;
  fabricAr: string;
  fitEn: string;
  fitAr: string;
  brand?: string;
  badge?: Badge;
  badgeEn?: string;
  badgeAr?: string;
  price: number;
  salePrice?: number;
  discountPercent?: number;
  department: Crumb;
  category: Crumb;
  colors: ProductColor[];
  sizeGuide?: SizeGuide | null;
}

/** A product's size chart in cm: BODY gives the wearer's measurements, GARMENT the piece's own. */
export interface SizeGuide {
  kind: "BODY" | "GARMENT";
  rows: SizeGuideRow[];
  noteEn?: string | null;
  noteAr?: string | null;
}

export interface SizeGuideRow {
  labelEn: string;
  labelAr: string;
  values: Record<string, string>;
}

export interface Facets {
  sizes: string[];
  colors: ColorDot[];
  minPrice?: number;
  maxPrice?: number;
}

export interface VariantLine {
  variantId: number;
  productSlug: string;
  nameEn: string;
  nameAr: string;
  colorEn: string;
  colorAr: string;
  sizeCode: string;
  imageUrl?: string;
  unitPrice: number;
  available: boolean;
  maxQuantity: number;
}

/** A bag line as shown to the shopper, whether it came from this browser or from the account. */
export interface BagItem {
  variantId: number;
  productSlug: string;
  nameEn: string;
  nameAr: string;
  colorEn: string;
  colorAr: string;
  sizeCode: string;
  imageUrl?: string;
  unitPrice: number;
  quantity: number;
  lineTotal: number;
  purchasable: boolean;
  maxQuantity: number;
}

export interface Cart {
  lines: BagItem[];
  count: number;
  subtotal: number;
}

export interface Governorate {
  id: number;
  code: string;
  nameEn: string;
  nameAr: string;
}

export interface DeliveryOption {
  id: number;
  code: string;
  type: "STANDARD" | "EXPRESS" | "PICKUP";
  nameEn: string;
  nameAr: string;
  estimateEn: string;
  estimateAr: string;
  noteEn: string;
  noteAr: string;
  fee: number;
}

export interface Quote {
  freeUnits?: number;
  lines: BagItem[];
  subtotal: number;
  discount: number;
  discountLabelEn: string;
  discountLabelAr: string;
  promo?: { code: string; applied: boolean; reason?: string };
  delivery?: {
    optionId: number;
    nameEn: string;
    nameAr: string;
    estimateEn: string;
    estimateAr: string;
    listFee: number;
    fee: number;
    free: boolean;
  };
  total: number;
  issues: { code: string; variantId?: number; message: string }[];
  readyToOrder: boolean;
}

export interface PolicyLink {
  slug: string;
  titleEn: string;
  titleAr: string;
}

export interface Policy extends PolicyLink {
  bodyEn: string;
  bodyAr: string;
}

export interface Faq {
  questionEn: string;
  questionAr: string;
  answerEn: string;
  answerAr: string;
}

export interface SiteContent {
  hero: {
    labelEn: string; labelAr: string; headlineEn: string; headlineAr: string; textEn: string; textAr: string;
    /** The home page photo chosen in the dashboard; when empty, the first featured product's photo is used. */
    imageUrl?: string;
    imagePublicId?: string;
    /** The piece the home photo opens when tapped; empty or missing opens the shop. */
    productSlug?: string | null;
  };
  announcement: { itemsEn: string[]; itemsAr: string[] };
  contact: {
    email: string; phone: string; whatsappNumber: string; hoursEn: string; hoursAr: string;
    addressEn: string; addressAr: string; instagram: string; facebook: string; tiktok: string;
  };
  policies: PolicyLink[];
  freeDeliveryThreshold?: number;
  paymentMethods: Record<PaymentMethod, boolean>;
  /** Present only while manual InstaPay is usable. */
  instapay?: {
    handle: string; instructionsEn: string; instructionsAr: string;
    /** InstaPay payment link (https://ipn.eg/S/...); empty when not set. */
    link?: string;
    /** The InstaPay QR image uploaded in the dashboard; empty when not set. */
    qrUrl?: string;
  };
  /** Present only while manual Vodafone Cash is usable. */
  vodafoneCash?: { number: string; instructionsEn: string; instructionsAr: string };
  /** Cash on delivery only up to this order total (EGP); absent or null = no limit. */
  codMaxTotal?: number | null;
  /** Meta Pixel ID set in the dashboard; absent while ads tracking is off. */
  metaPixelId?: string | null;
  /** TikTok Pixel ID set in the dashboard; absent while TikTok tracking is off. */
  tiktokPixelId?: string | null;
  /** Google Analytics 4 Measurement ID (G-...) set in the dashboard; absent while off. */
  ga4MeasurementId?: string | null;
  /** Meta domain verification code; rendered as a meta tag so Meta can verify lupinwear.store. */
  metaDomainVerification?: string | null;
  /** Google Search Console verification code; rendered as a meta tag. */
  googleSiteVerification?: string | null;
  /** Automatic offers running now that end within three days, the one ending first at the start. */
  flashOffers?: FlashOffer[];
}

export interface FlashOffer {
  id: number;
  nameEn: string;
  nameAr: string;
  type: "PERCENT" | "FIXED" | "FREE_DELIVERY" | "BUY_X_GET_Y" | "SET_PRICE";
  /** Percent, amount off, or for SET_PRICE what one of each piece costs together. */
  value: number;
  minOrderValue: number;
  endsAt: string;
  /** Absent when the offer covers the whole store. */
  productSlugs?: string[] | null;
  /** SET_PRICE only: for each place in the set, the products the customer can choose from. */
  setPieces?: string[][] | null;
}

export type PaymentMethod = "COD" | "CARD" | "WALLET" | "FAWRY" | "INSTAPAY_MANUAL" | "VODAFONE_CASH_MANUAL";

export type OrderStatus =
  | "PENDING" | "AWAITING_PAYMENT" | "PAID" | "CONFIRMED" | "PROCESSING" | "SHIPPED" | "DELIVERED"
  | "CANCELLED" | "REFUNDED";

export interface OrderItem {
  productNameEn: string;
  productNameAr: string;
  colorEn: string;
  colorAr: string;
  sizeCode: string;
  imageUrl?: string;
  unitPrice: number;
  quantity: number;
  lineTotal: number;
}

export interface Order {
  reference: string;
  status: OrderStatus;
  paymentStatus: string;
  paymentMethod?: PaymentMethod;
  subtotal: number;
  discountTotal: number;
  discountLabelEn: string;
  discountLabelAr: string;
  promoCode?: string;
  deliveryFee: number;
  total: number;
  customerName: string;
  customerPhone: string;
  governorateEn: string;
  governorateAr: string;
  city: string;
  addressLine: string;
  deliveryNotes?: string;
  deliveryNameEn: string;
  deliveryNameAr: string;
  deliveryEstimateEn: string;
  deliveryEstimateAr: string;
  placedAt: string;
  cancelledAt?: string;
  undoExpiresAt?: string;
  canCancel: boolean;
  canUndo: boolean;
  /** What the customer still has to do to pay, decided by the server. */
  paymentAction?: "PAYMOB" | "TRANSFER";
  transferReference?: string;
  items: OrderItem[];
  history: { status: OrderStatus; at: string }[];
  /** Set once the order has been handed to a courier. */
  carrier?: string;
  trackingNumber?: string;
  /** The courier's own tracking page, when staff added one. */
  trackingUrl?: string;
}

export interface OrderSummary {
  reference: string;
  status: OrderStatus;
  total: number;
  placedAt: string;
  itemCount: number;
}

export interface Me {
  id: string;
  email?: string;
  phone?: string;
  fullName: string;
  roles: string[];
  emailVerified: boolean;
  preferredLang: Lang;
  /** Checked out without an account: no email or password; only this browser's session leads back to it. */
  guest?: boolean;
  /**
   * Staff only: two-step sign-in. ON = this sign-in passed the app code; SETUP = not switched on yet
   * (the dashboard asks for it); SIGN_IN_AGAIN = switched on, but this sign-in is older than that.
   */
  twoFactor?: "ON" | "SETUP" | "SIGN_IN_AGAIN";
}

// Mirrors store.lupinwear.look.LookDtos (public read models).

export interface LookCard {
  slug: string;
  titleEn: string;
  titleAr: string;
  imageUrl: string;
  aiGenerated: boolean;
  itemCount: number;
  total: number;
}

export interface LookColor {
  id: number;
  nameEn: string;
  nameAr: string;
  hex: string;
  imageUrl?: string;
  variants: Variant[];
}

export type LookRole = "TOP" | "BOTTOM" | "ONE_PIECE" | "OUTER" | "ACCESSORY";

export interface LookItem {
  productSlug: string;
  nameEn: string;
  nameAr: string;
  categoryEn: string;
  categoryAr: string;
  role: LookRole;
  price: number;
  salePrice?: number;
  discountPercent?: number;
  descriptionEn: string;
  descriptionAr: string;
  fabricEn: string;
  fabricAr: string;
  fitEn: string;
  fitAr: string;
  /** The colour worn in the photo. */
  colorId: number;
  inStock: boolean;
  colors: LookColor[];
}

export interface LookDetail {
  slug: string;
  titleEn: string;
  titleAr: string;
  descriptionEn: string;
  descriptionAr: string;
  imageUrl: string;
  aiGenerated: boolean;
  items: LookItem[];
  total: number;
  fullPrice: number;
  pairsWith: ProductCard[];
  otherLooks: LookCard[];
}
