// "Giọng AI Gemini": natural English speech from Google's Gemini TTS, using the learner's own
// Gemini API key (the same one as the AI chat, kept only on this device). Every sentence is cached,
// so a lesson heard once replays instantly and costs no quota. Any failure returns an error and the
// caller falls back to the plain online voice.

const BASE = 'https://generativelanguage.googleapis.com/v1beta';
/** Newest first; the first that answers is remembered. 'interactions' is the current API shape. */
export const TTS_MODELS = [
  { api: 'interactions', model: 'gemini-3.8-flash-tts' },
  { api: 'interactions', model: 'gemini-3.8-flash-lite-tts' },
  { api: 'generate', model: 'gemini-2.5-flash-preview-tts' },
];

export const AI_VOICES = [
  { id: 'Kore', label: 'Kore · nữ, rõ ràng', female: true },
  { id: 'Erinome', label: 'Erinome · nữ, trong trẻo', female: true },
  { id: 'Sulafat', label: 'Sulafat · nữ, ấm áp', female: true },
  { id: 'Charon', label: 'Charon · nam, truyền cảm', female: false },
  { id: 'Iapetus', label: 'Iapetus · nam, rõ ràng', female: false },
  { id: 'Achird', label: 'Achird · nam, thân thiện', female: false },
];

/** Story characters keep different voices: a low pitch gets a man's voice, a high one a woman's. */
export function voiceForPitch(chosen, pitch = 1) {
  const me = AI_VOICES.find((v) => v.id === chosen) || AI_VOICES[0];
  if (pitch < 0.95) return me.female ? 'Charon' : me.id;
  if (pitch > 1.1) return me.female ? me.id : 'Kore';
  return me.id;
}

export const styleFor = (accent, slow) =>
  `natural, warm and clear, like a friendly English teacher, ${accent === 'UK' ? 'British' : 'American'} accent${slow ? ', speaking slowly and carefully' : ''}`;

export function requestFor({ api, model }, text, voice, style) {
  if (api === 'interactions')
    return {
      url: `${BASE}/interactions`,
      body: {
        model,
        input: [{ type: 'user_input', content: [{ type: 'text', text, annotations: [{ type: 'speech_metadata', style }] }] }],
        response_format: { type: 'audio', mime_type: 'audio/wav' },
        generation_config: { speech_config: [{ voice }] },
      },
    };
  return {
    url: `${BASE}/models/${model}:generateContent`,
    body: {
      contents: [{ parts: [{ text: `Say in a ${style} voice: ${text}` }] }],
      generationConfig: { responseModalities: ['AUDIO'], speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName: voice } } } },
    },
  };
}

/** The first base64 audio in a response, whatever the API shape ({ data, mimeType|mime_type }). */
export function findAudio(node) {
  if (!node || typeof node !== 'object') return null;
  const mime = node.mimeType || node.mime_type || '';
  if (typeof node.data === 'string' && node.data.length > 100 && (/audio|l16|pcm|wav/i.test(mime) || node.data.startsWith('UklGR'))) return { data: node.data, mime };
  for (const v of Object.values(node)) {
    const hit = findAudio(v);
    if (hit) return hit;
  }
  return null;
}

/** A 44-byte RIFF header for 16-bit mono PCM, so raw audio/l16 plays in an <audio> element. */
export function wavHeader(byteLength, sampleRate = 24000) {
  const h = new DataView(new ArrayBuffer(44));
  const text = (at, s) => [...s].forEach((c, i) => h.setUint8(at + i, c.charCodeAt(0)));
  text(0, 'RIFF'); h.setUint32(4, 36 + byteLength, true); text(8, 'WAVE'); text(12, 'fmt ');
  h.setUint32(16, 16, true); h.setUint16(20, 1, true); h.setUint16(22, 1, true); h.setUint32(24, sampleRate, true);
  h.setUint32(28, sampleRate * 2, true); h.setUint16(32, 2, true); h.setUint16(34, 16, true);
  text(36, 'data'); h.setUint32(40, byteLength, true);
  return new Uint8Array(h.buffer);
}

/** Audio bytes as a playable WAV blob; raw PCM gets a header, WAV is kept as it is. */
export function toWav(base64, mime) {
  const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
  const isWav = bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46; // "RIFF"
  if (isWav) return new Blob([bytes], { type: 'audio/wav' });
  const rate = +(String(mime).match(/rate=(\d+)/)?.[1] || 24000);
  return new Blob([wavHeader(bytes.length, rate), bytes], { type: 'audio/wav' });
}

// ---- Fetching and caching ----------------------------------------------------------

const CACHE = 'speakeasy-ai-voice-v1';
const memory = new Map();
let workingModel = null;
let pausedUntil = 0; // after a quota error, rest until this time instead of failing every sentence

export class VoiceError extends Error {}

/** True while the AI voice should be tried at all (a key exists and it is not resting after a 429). */
export const aiVoiceUsable = (apiKey) => !!apiKey && Date.now() > pausedUntil;

/** A blob: URL for `text` in the AI voice, from memory, the device cache, or Gemini. */
export async function aiVoiceUrl(text, { apiKey, voice, accent, slow }) {
  const key = `${voice}|${accent}|${slow ? 1 : 0}|${text}`;
  if (memory.has(key)) return memory.get(key);
  const cacheReq = new Request(`https://cache.speakeasy/ai-voice?k=${encodeURIComponent(key)}`);
  let blob = null;
  try { blob = await (await (await caches.open(CACHE)).match(cacheReq))?.blob(); } catch { /* no Cache API */ }
  if (!blob) {
    blob = await synthesize(text, apiKey, voice, styleFor(accent, slow));
    try { await (await caches.open(CACHE)).put(cacheReq, new Response(blob)); } catch { /* storage full */ }
  }
  const url = URL.createObjectURL(blob);
  memory.set(key, url);
  return url;
}

async function synthesize(text, apiKey, voice, style) {
  if (!aiVoiceUsable(apiKey)) throw new VoiceError('AI voice resting');
  const models = [workingModel, ...TTS_MODELS.filter((m) => m !== workingModel)].filter(Boolean);
  let last = 'Giọng AI chưa trả lời.';
  for (const m of models) {
    const { url, body } = requestFor(m, text, voice, style);
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 20000);
    try {
      const res = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json', 'x-goog-api-key': apiKey }, body: JSON.stringify(body), signal: ctrl.signal });
      if (res.status === 429) { pausedUntil = Date.now() + 10 * 60000; throw new VoiceError('Giọng AI đã hết lượt miễn phí, tạm dùng giọng thường.'); }
      if (res.status === 400 && /api key/i.test(await res.clone().text())) throw new VoiceError('Gemini API key không hợp lệ.');
      if (!res.ok) { last = `Giọng AI lỗi ${res.status} (${m.model}).`; continue; }
      const audio = findAudio(await res.json());
      if (!audio) { last = `Giọng AI không trả về âm thanh (${m.model}).`; continue; }
      workingModel = m;
      return toWav(audio.data, audio.mime);
    } catch (e) {
      if (e instanceof VoiceError) throw e;
      // A timeout or a dropped connection is the network, not the model: stop here so the online
      // voice takes over now instead of after every model has timed out too.
      throw new VoiceError(e.name === 'AbortError' ? 'Giọng AI phản hồi quá chậm.' : 'Không kết nối được giọng AI.');
    } finally {
      clearTimeout(timer);
    }
  }
  throw new VoiceError(last);
}
