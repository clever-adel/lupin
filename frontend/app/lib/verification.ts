/** Accepts the code alone or the whole <meta ... content="CODE"> tag that Meta and Google show. */
export function verificationCode(input: string): string {
  const fromTag = /content\s*=\s*["']([^"']*)["']/i.exec(input);
  return (fromTag?.[1] ?? input).trim();
}
