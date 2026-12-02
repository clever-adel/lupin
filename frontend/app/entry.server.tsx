import { isbot } from "isbot";
import { renderToReadableStream } from "react-dom/server";
import type { EntryContext } from "react-router";
import { ServerRouter } from "react-router";
import { NonceContext } from "./lib/nonce";

/**
 * Only scripts carrying this request's random nonce may run, so injected markup cannot execute code.
 * Styles still allow inline (React style attributes). Scripts, styles and fonts all come from this origin.
 */
function contentSecurityPolicy(nonce: string): string {
  return [
    "default-src 'self'",
    // Ads and analytics, each loaded only when the owner set its ID: connect.facebook.net (Meta Pixel),
    // analytics.tiktok.com (TikTok Pixel), www.googletagmanager.com (Google Analytics 4).
    `script-src 'self' 'nonce-${nonce}' https://connect.facebook.net https://analytics.tiktok.com https://analytics-sg.tiktok.com https://*.googletagmanager.com`,
    "style-src 'self' 'unsafe-inline'",
    "font-src 'self'",
    "img-src 'self' data: https://res.cloudinary.com https://www.facebook.com https://*.tiktok.com https://*.google-analytics.com https://*.googletagmanager.com",
    "connect-src 'self' https://www.facebook.com https://connect.facebook.net https://*.tiktok.com https://*.tiktokw.us https://*.google-analytics.com https://*.analytics.google.com https://*.googletagmanager.com",
    // The Pixel sends a large event (a product view with its details) as a form posted into a hidden
    // frame on www.facebook.com; without these two the browser drops that event.
    "frame-src https://www.facebook.com",
    "object-src 'none'",
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self' https://www.facebook.com",
  ].join("; ");
}

// Streaming server render for the Workers runtime (no Node streams).
export default async function handleRequest(
  request: Request,
  responseStatusCode: number,
  responseHeaders: Headers,
  routerContext: EntryContext,
) {
  let shellRendered = false;
  let status = responseStatusCode;
  const random = crypto.getRandomValues(new Uint8Array(16));
  const nonce = btoa(String.fromCharCode(...random));

  const body = await renderToReadableStream(
    <NonceContext.Provider value={nonce}>
      <ServerRouter context={routerContext} url={request.url} nonce={nonce} />
    </NonceContext.Provider>,
    {
      nonce,
      signal: request.signal,
      onError(error: unknown) {
        status = 500;
        // Errors before the shell is ready reject the promise above and are handled by the router.
        if (shellRendered) console.error(error);
      },
    },
  );
  shellRendered = true;

  // Crawlers and single-page-mode get the complete document rather than a stream.
  if (isbot(request.headers.get("user-agent") ?? "") || routerContext.isSpaMode) {
    await body.allReady;
  }

  responseHeaders.set("Content-Type", "text/html; charset=utf-8");
  // Vite's dev client needs websockets and eval, so the policy is enforced on built output only.
  if (!import.meta.env.DEV) {
    responseHeaders.set("Content-Security-Policy", contentSecurityPolicy(nonce));
  }
  return new Response(body, { headers: responseHeaders, status });
}
