import { afterEach, describe, expect, it, vi } from 'vitest';
import { randomId } from './random-id';

describe('randomId', () => {
  afterEach(() => vi.restoreAllMocks());

  it('falls back to getRandomValues where randomUUID is missing (plain-HTTP LAN origins)', () => {
    const original = crypto.randomUUID;
    Object.defineProperty(crypto, 'randomUUID', { value: undefined, configurable: true });
    try {
      const a = randomId(), b = randomId();
      expect(a).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
      expect(a).not.toBe(b);
      expect(a).toMatch(/^[A-Za-z0-9_-]{8,128}$/); // the host's batch requestId format
    } finally {
      Object.defineProperty(crypto, 'randomUUID', { value: original, configurable: true });
    }
  });

  it('uses randomUUID where it exists', () => {
    expect(randomId()).toMatch(/^[0-9a-f-]{36}$/);
  });
});
