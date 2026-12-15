import { inflateSync } from "node:zlib";

const PNG_SIGNATURE = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
const CHANNELS_BY_COLOR_TYPE = { 0: 1, 2: 3, 4: 2, 6: 4 };

function readChunks(buffer) {
  let offset = 8;
  let header = null;
  const dataChunks = [];
  while (offset + 8 <= buffer.length) {
    const length = buffer.readUInt32BE(offset);
    const type = buffer.toString("ascii", offset + 4, offset + 8);
    const start = offset + 8;
    const chunk = buffer.subarray(start, start + length);
    if (type === "IHDR") {
      header = {
        width: chunk.readUInt32BE(0),
        height: chunk.readUInt32BE(4),
        bitDepth: chunk[8],
        colorType: chunk[9],
        interlace: chunk[12],
      };
    } else if (type === "IDAT") {
      dataChunks.push(chunk);
    } else if (type === "IEND") {
      break;
    }
    offset = start + length + 4;
  }
  if (!header) throw new Error("PNG has no IHDR chunk.");
  return { header, dataChunks };
}

function unfilter(raw, header, channels) {
  const stride = header.width * channels;
  const output = Buffer.alloc(header.height * stride);
  let position = 0;
  for (let y = 0; y < header.height; y++) {
    const filter = raw[position++];
    const line = raw.subarray(position, position + stride);
    position += stride;
    const prior =
      y === 0
        ? Buffer.alloc(stride)
        : output.subarray((y - 1) * stride, y * stride);
    const target = output.subarray(y * stride, (y + 1) * stride);
    for (let x = 0; x < stride; x++) {
      const left = x >= channels ? target[x - channels] : 0;
      const up = prior[x];
      const upLeft = x >= channels ? prior[x - channels] : 0;
      const value = line[x];
      let result;
      if (filter === 0) result = value;
      else if (filter === 1) result = value + left;
      else if (filter === 2) result = value + up;
      else if (filter === 3) result = value + ((left + up) >> 1);
      else if (filter === 4) {
        const p = left + up - upLeft;
        const pa = Math.abs(p - left);
        const pb = Math.abs(p - up);
        const pc = Math.abs(p - upLeft);
        result = value + (pa <= pb && pa <= pc ? left : pb <= pc ? up : upLeft);
      } else {
        throw new Error(`Unsupported PNG filter ${filter}.`);
      }
      target[x] = result & 0xff;
    }
  }
  return output;
}

/**
 * Decodes a non-interlaced 8-bit PNG and reports how many distinct pixel
 * values it contains. A single value means a blank image, so this separates a
 * real export from a valid but empty file without adding a dependency.
 */
export function inspectPng(buffer) {
  if (buffer.length < 8 || !buffer.subarray(0, 8).equals(PNG_SIGNATURE)) {
    throw new Error("The export is not a PNG file.");
  }
  const { header, dataChunks } = readChunks(buffer);
  const channels = CHANNELS_BY_COLOR_TYPE[header.colorType];
  if (!channels || header.bitDepth !== 8 || header.interlace !== 0) {
    return { header, decoded: false, distinctColors: null };
  }
  const pixels = unfilter(
    inflateSync(Buffer.concat(dataChunks)),
    header,
    channels,
  );
  const colors = new Set();
  for (let i = 0; i < pixels.length; i += channels) {
    colors.add(pixels.subarray(i, i + channels).toString("hex"));
    if (colors.size > 256) break;
  }
  return { header, decoded: true, distinctColors: colors.size };
}
