import { describe, expect, it } from "vitest";
import { verificationCode } from "./verification";

describe("domain verification code", () => {
  it("takes the code from the whole meta tag Meta or Google shows", () => {
    expect(verificationCode('<meta name="facebook-domain-verification" content="abc123def456ghi789" />')).toBe("abc123def456ghi789");
    expect(verificationCode("<meta name='google-site-verification' content='Abc_123-xyz7890'>")).toBe("Abc_123-xyz7890");
  });

  it("keeps a pasted code as it is, without spaces around it", () => {
    expect(verificationCode("  abc123def456ghi789 ")).toBe("abc123def456ghi789");
    expect(verificationCode("")).toBe("");
  });
});
