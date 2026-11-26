// "Kiểm tra âm thanh" in Settings: speaks a test line, then shows what the speech engine reported,
// so a learner with no sound can send a screenshot instead of guessing.
import { AI_VOICES } from '../gemini-voice.js';
import { speaker, toast } from '../speech.js';
import { AiSettings, Progress } from '../store.js';
import { esc, openDialog } from '../ui.js';

const TEST = 'Hello! Can you hear me clearly?';

export const soundCheckRow = () => `
  <div class="row center-v mt"><span class="semi grow">🎙️ Giọng AI Gemini (tự nhiên nhất)</span>
    <button class="chip-toggle ${speaker.aiVoice ? 'on' : ''}" data-act="aiVoice">${speaker.aiVoice ? 'Đang bật' : 'Đang tắt'}</button></div>
  ${speaker.aiVoice ? `<div class="chips wrap">${AI_VOICES.map((v) => `<button class="cat-chip ${speaker.aiVoiceName === v.id ? 'on' : ''}" data-act="aiVoiceName" data-v="${v.id}">${esc(v.label)}</button>`).join('')}</div>` : ''}
  <p class="muted tiny">${AiSettings.get().apiKey ? 'Đọc bằng giọng AI của Google Gemini với key của bạn, nghe như người thật. Câu nào đã nghe được lưu lại trên máy, nghe lại không tốn lượt. Hết lượt miễn phí thì app tự chuyển sang giọng thường.' : 'Cần nhập Gemini API key (ở dưới) để dùng giọng AI. Chưa có key thì app dùng giọng thường.'}</p>
  <div class="row center-v mt"><span class="semi grow">🌐 Giọng đọc online</span>
    <button class="chip-toggle ${speaker.online ? 'on' : ''}" data-act="onlineVoice">${speaker.online ? 'Đang bật' : 'Đang tắt'}</button></div>
  <p class="muted tiny">Đọc bằng giọng tải từ Google, phát như video, dùng khi máy báo đang đọc mà không ra tiếng (hay gặp trên iPad/iPhone, nên ở đó được bật sẵn). Cần có mạng; mất mạng thì app tự đọc bằng giọng của máy.</p>
  <div class="semi mt">🔊 Không nghe thấy tiếng?</div>
  <button class="btn outline" data-act="soundCheck">🔊 Kiểm tra âm thanh</button>`;

function report() {
  const synth = window.speechSynthesis;
  const standalone = window.matchMedia?.('(display-mode: standalone)').matches || navigator.standalone;
  const v = speaker.voice();
  const rows = [
    ['Bộ đọc của trình duyệt', synth ? 'có' : 'KHÔNG CÓ'],
    ['Số giọng tiếng Anh', `${speaker.englishVoices().length} / ${speaker.voices.length} giọng`],
    ['Giọng đang dùng', v ? `${v.name} (${v.lang})` : 'mặc định của máy'],
    ['Đang đọc', synth ? `${synth.speaking ? 'có' : 'không'}${synth.paused ? ', đang tạm dừng' : ''}` : '-'],
    ['Giọng AI', speaker.aiActive() ? `bật · ${speaker.aiVoiceName}` : speaker.aiVoice ? 'bật nhưng chưa dùng được (thiếu key hoặc hết lượt)' : 'tắt'],
    ['Giọng online', speaker.online ? 'đang bật' : 'đang tắt'],
    ['Chế độ âm thanh', navigator.audioSession?.type || 'không hỗ trợ'],
    ['Mở từ', standalone ? 'biểu tượng màn hình chính' : 'trình duyệt'],
    ['Sự kiện', (speaker.events || []).join(' · ') || 'chưa có'],
    ['Thiết bị', navigator.userAgent.replace(/^Mozilla\/5\.0 /, '').slice(0, 120)],
  ];
  const heard = (speaker.events || []).some((e) => / start/.test(e));
  return `<p>${heard ? '✅ Máy đã bắt đầu đọc. Nếu vẫn không nghe, kiểm tra âm lượng và nút tắt tiếng.' : '⚠️ Máy chưa phát được tiếng.'}</p>
    <ul class="small check-list">
      <li>Tăng âm lượng, tắt chế độ im lặng (Trung tâm điều khiển › biểu tượng chuông).</li>
      <li>Tắt Bluetooth nếu máy đang nối tai nghe/loa khác.</li>
      <li>Cài đặt › Trợ năng › Nội dung được đọc › Giọng nói › Tiếng Anh: tải một giọng (ví dụ Samantha).</li>
    </ul>
    <table class="diag">${rows.map(([k, val]) => `<tr><td class="muted">${esc(k)}</td><td>${esc(val)}</td></tr>`).join('')}</table>
    ${speaker.online ? '' : '<p><b>Máy báo đang đọc mà không nghe gì?</b> Bật “Giọng đọc online” ngay dưới phần Cài đặt rồi thử lại.</p>'}
    <p class="muted tiny">Vẫn không được? Chụp màn hình này gửi người hỗ trợ.</p>`;
}

export const soundCheckActions = {
  aiVoice: () => {
    speaker.aiVoice = !speaker.aiVoice;
    Progress.set({ aiVoice: speaker.aiVoice });
    if (speaker.aiVoice && !AiSettings.get().apiKey) toast('Nhập Gemini API key ở phần Cài đặt để dùng giọng AI.');
    else speaker.say(speaker.aiVoice ? 'Hi! This is the AI voice. Does it sound natural to you?' : 'AI voice is off.');
  },
  aiVoiceName: (d) => {
    speaker.aiVoiceName = d.v;
    Progress.set({ aiVoiceName: d.v });
    speaker.say('Hi! This is how I sound. Shall we practise together?');
  },
  onlineVoice: () => {
    speaker.online = !speaker.online;
    Progress.set({ onlineVoice: speaker.online });
    speaker.say(speaker.online ? 'Online voice is on. Can you hear me now?' : 'Device voice is on.');
  },
  soundCheck: () => {
    speaker.events = [];
    speaker.say(TEST);
    openDialog({ icon: '🔊', title: 'Đang đọc thử…', body: '<p class="muted">Bạn có nghe câu “Hello! Can you hear me clearly?” không?</p>', buttons: [{ label: 'Đóng' }] });
    setTimeout(() => {
      const body = document.querySelector('.dialog-body');
      const title = document.querySelector('.dialog-title');
      if (body) body.innerHTML = report();
      if (title) title.textContent = 'Kết quả kiểm tra';
    }, 2500);
    return false;
  },
};
