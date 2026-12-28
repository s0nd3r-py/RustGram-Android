import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  ALLOWED_PET_IDS,
  DEFAULT_PET_ID,
  BoundedRateLimiter,
  applyPetUpdate,
  defaultPetRecord,
  isAllowedPetId,
  parsePetUpdateRequest,
  petEtag,
} from '../src/pets.ts';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const catalogPath = path.resolve(__dirname, '../../TMessagesProj/src/main/assets/pets/catalog.json');

test('worker allowed pet catalog exactly matches Android assets/pets/catalog.json', () => {
  const catalog = JSON.parse(fs.readFileSync(catalogPath, 'utf8'));
  const assetIds = new Set(catalog.pets.map((p) => p.id));
  assert.deepEqual(ALLOWED_PET_IDS, assetIds);
  assert.equal(catalog.defaultPetId, DEFAULT_PET_ID);
  assert.equal(DEFAULT_PET_ID, 'clawd');
});

test('defaultPetRecord returns enabled clawd at version 0', () => {
  const rec = defaultPetRecord('12345');
  assert.deepEqual(rec, {
    user_id: '12345',
    pet_id: 'clawd',
    pet_enabled: true,
    updated_at: 0,
    version: 0,
  });
});

test('parsePetUpdateRequest validates catalog, types, and user_id spoofing', () => {
  assert.equal(isAllowedPetId('clawd'), true);
  assert.equal(isAllowedPetId('frog'), true);
  assert.equal(isAllowedPetId('dragon'), false);

  const ok = parsePetUpdateRequest({ pet_id: '  CAT ', pet_enabled: true, base_version: 0 }, '100');
  assert.equal(ok.ok, true);
  assert.equal(ok.value.pet_id, 'cat');
  assert.equal(ok.value.pet_enabled, true);
  assert.equal(ok.value.base_version, 0);

  const unknownPet = parsePetUpdateRequest({ pet_id: 'unicorn' }, '100');
  assert.equal(unknownPet.ok, false);
  assert.equal(unknownPet.status, 400);

  const spoofed = parsePetUpdateRequest({ user_id: '999', pet_id: 'frog' }, '100');
  assert.equal(spoofed.ok, false);
  assert.equal(spoofed.status, 403);

  const sameUserOk = parsePetUpdateRequest({ user_id: '100', pet_id: 'frog' }, '100');
  assert.equal(sameUserOk.ok, true);

  const badEnabled = parsePetUpdateRequest({ pet_id: 'dog', pet_enabled: 'yes' }, '100');
  assert.equal(badEnabled.ok, false);
  assert.equal(badEnabled.status, 400);

  const badVersion = parsePetUpdateRequest({ pet_id: 'dog', base_version: -1 }, '100');
  assert.equal(badVersion.ok, false);
  assert.equal(badVersion.status, 400);

  const nullBody = parsePetUpdateRequest(null, '100');
  assert.equal(nullBody.ok, false);
  assert.equal(nullBody.status, 400);
});

test('applyPetUpdate enforces version increments, idempotency, and 409 conflicts', () => {
  const first = applyPetUpdate('42', null, { pet_id: 'cat', pet_enabled: true, base_version: 0 }, 1000);
  assert.equal(first.ok, true);
  assert.equal(first.changed, true);
  assert.equal(first.record.version, 1);
  assert.equal(first.record.updated_at, 1000);

  const same = applyPetUpdate('42', first.record, { pet_id: 'cat', pet_enabled: true, base_version: 1 }, 1010);
  assert.equal(same.ok, true);
  assert.equal(same.changed, false);
  assert.equal(same.record.version, 1);
  assert.equal(same.record.updated_at, 1000);

  const conflict = applyPetUpdate('42', first.record, { pet_id: 'frog', pet_enabled: true, base_version: 0 }, 1020);
  assert.equal(conflict.ok, false);
  assert.equal(conflict.status, 409);
  assert.equal(conflict.current.pet_id, 'cat');
  assert.equal(conflict.current.version, 1);

  const second = applyPetUpdate('42', first.record, { pet_id: 'frog', pet_enabled: false, base_version: 1 }, 1030);
  assert.equal(second.ok, true);
  assert.equal(second.changed, true);
  assert.equal(second.record.version, 2);
  assert.equal(second.record.pet_id, 'frog');
  assert.equal(second.record.pet_enabled, false);
  assert.notEqual(petEtag(first.record), petEtag(second.record));
});

test('BoundedRateLimiter limits bursts, recovers after window, and bounds keys', () => {
  const lim = new BoundedRateLimiter(3, 1000, 4);
  assert.equal(lim.check('a', 100).allowed, true);
  assert.equal(lim.check('a', 200).allowed, true);
  assert.equal(lim.check('a', 300).allowed, true);
  const blocked = lim.check('a', 400);
  assert.equal(blocked.allowed, false);
  assert.ok(blocked.retryAfterSec >= 1);
  assert.equal(lim.check('a', 1101).allowed, true);

  for (let i = 0; i < 20; i++) {
    lim.check(`ip-${i}`, 2000);
  }
  assert.ok(lim.buckets.size <= 4);
});
