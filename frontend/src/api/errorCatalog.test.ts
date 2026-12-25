import fs from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  ERROR_CATALOG,
  ERROR_CODES,
  ERROR_COUNT,
} from './generated/errorCatalog';

describe('generated error catalog', () => {
  it('contains 62 unique stable error codes', () => {
    expect(ERROR_COUNT).toBe(62);
    expect(ERROR_CODES).toHaveLength(62);
    expect(new Set(ERROR_CODES).size).toBe(62);
    expect(ERROR_CODES).toContain('INVENTORY_INSUFFICIENT');
    expect(ERROR_CATALOG.INVENTORY_INSUFFICIENT.description).toContain('库存不足');
  });

  it('stays in sync with specs/errors/error-codes.json', () => {
    const specPath = path.resolve(process.cwd(), '..', 'specs', 'errors', 'error-codes.json');
    const spec = JSON.parse(fs.readFileSync(specPath, 'utf8')) as {
      codes: Array<{ code: string; group: string; http_status: number[]; description: string }>;
    };
    expect(spec.codes).toHaveLength(ERROR_COUNT);
    for (const item of spec.codes) {
      expect(ERROR_CATALOG[item.code as keyof typeof ERROR_CATALOG]).toEqual({
        group: item.group,
        httpStatus: item.http_status[0],
        description: item.description,
      });
    }
  });
});
