import { createHash } from "node:crypto";
import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { deflateRawSync } from "node:zlib";

const FIXTURE_DIR = dirname(fileURLToPath(import.meta.url));
const MARKER_FILE = "e2e-server-version-marker.so";

function crc32(buffer) {
  let crc = 0xffffffff;
  for (const byte of buffer) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit += 1) {
      crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function u16(value) {
  const out = Buffer.alloc(2);
  out.writeUInt16LE(value);
  return out;
}

function u32(value) {
  const out = Buffer.alloc(4);
  out.writeUInt32LE(value >>> 0);
  return out;
}

function buildZip(entries) {
  const localParts = [];
  const centralParts = [];
  let offset = 0;

  for (const [name, content] of entries) {
    const nameBytes = Buffer.from(name, "utf8");
    const bytes = Buffer.from(content);
    const compressed = deflateRawSync(bytes);
    const checksum = crc32(bytes);

    const localHeader = Buffer.concat([
      u32(0x04034b50),
      u16(20),
      u16(0x0800),
      u16(8),
      u16(0),
      u16(0),
      u32(checksum),
      u32(compressed.length),
      u32(bytes.length),
      u16(nameBytes.length),
      u16(0),
      nameBytes,
    ]);
    localParts.push(localHeader, compressed);

    centralParts.push(
      Buffer.concat([
        u32(0x02014b50),
        u16(20),
        u16(20),
        u16(0x0800),
        u16(8),
        u16(0),
        u16(0),
        u32(checksum),
        u32(compressed.length),
        u32(bytes.length),
        u16(nameBytes.length),
        u16(0),
        u16(0),
        u16(0),
        u16(0),
        u32(0),
        u32(offset),
        nameBytes,
      ]),
    );
    offset += localHeader.length + compressed.length;
  }

  const central = Buffer.concat(centralParts);
  const end = Buffer.concat([
    u32(0x06054b50),
    u16(0),
    u16(0),
    u16(entries.length),
    u16(entries.length),
    u32(central.length),
    u32(offset),
    u16(0),
  ]);
  return Buffer.concat([...localParts, central, end]);
}

function sha256(content) {
  return createHash("sha256").update(content).digest("hex");
}

function packageEntries(name, files) {
  const manifest = {
    schemaVersion: 1,
    name,
    version: "e2e-2026.10.25",
    files: files.map(({ category, path, content }) => ({
      category,
      path,
      sha256: sha256(content),
    })),
  };
  const entries = [["manifest.json", JSON.stringify(manifest, null, 2)]];
  for (const file of files) entries.push([file.path, file.content]);
  return entries;
}

const inspectMarker = "E2E_INSPECT_ONLY marker=e2e-fixture-v1\n";
const preview = buildZip(
  packageEntries("DNF E2E 预检包", [{
    category: "dp2",
    path: `dp2/${MARKER_FILE}`,
    content: inspectMarker,
  }]),
);

const applyMarker = `E2E_SERVER_VERSION_APPLY e2e-fixture-v1 ${"a".repeat(128)}\n`;
const apply = buildZip(
  packageEntries("DNF E2E 版本替换", [{
    category: "dp2",
    path: `dp2/${MARKER_FILE}`,
    content: applyMarker,
  }]),
);

mkdirSync(FIXTURE_DIR, { recursive: true });
writeFileSync(join(FIXTURE_DIR, "server-version-preview.zip"), preview);
writeFileSync(join(FIXTURE_DIR, "server-version-apply.zip"), apply);

console.log(
  JSON.stringify({
    fixtureDir: FIXTURE_DIR,
    markerPath: `dp/${MARKER_FILE}`,
    previewSha256: sha256(preview),
    applySha256: sha256(apply),
  }),
);
