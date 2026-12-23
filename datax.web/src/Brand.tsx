export function Mark() {
  return <svg viewBox="0 0 34 32" width="33" height="31" aria-hidden="true">
    <path fill="#5495ff" d="M1 6 12 0l11 6-11 6zM1 9l10 6v12L1 21z" />
    <path fill="#62e0ef" d="M33 11 23 5 12 11l11 6zM33 14l-9 5v12l9-5z" />
    <path fill="#fff" d="m13 14 9 5v12l-9-5z" />
  </svg>
}
export function Illustration() {
  return <svg viewBox="0 0 420 260" className="illustration" aria-hidden="true">
    <defs>
      <linearGradient id="side" x1="0" x2="1">
        <stop stopColor="#6baeff" /><stop offset=".5" stopColor="#4980f1" /><stop offset=".5" stopColor="#225ce2" /><stop offset="1" stopColor="#5287ff" />
      </linearGradient>
      <linearGradient id="face" x1="0" x2=".65" y1="0" y2="1">
        <stop stopColor="#fff" /><stop offset="1" stopColor="#e2f1ff" />
      </linearGradient>
      <g id="plane">
        <path d="M-83 -1v19q0 5 7 9l69 39q7 4 14 0l69-39q7-4 7-9V-1z" fill="url(#side)" />
        <path d="M-76 -8 -7 -47Q0 -51 7 -47L76 -8Q90 0 76 8L7 47Q0 51-7 47L-76 8Q-90 0-76 -8Z"
          fill="url(#face)" stroke="#9ec4ff" strokeWidth="1.5" />
        <path d="m-67 18 13 7m5 3 2 1" fill="none" stroke="white" strokeWidth="3" strokeLinecap="round" />
      </g>
    </defs>
    <g stroke="#a3c7ff" fill="none" strokeWidth="1.4">
      <path d="m16 95 72-43 85 48m74 18 82-48 73 40M22 168l75 43 56-32m114 0 63 36 69-40" strokeDasharray="5 5" />
      <path d="m71 134 68 39m119-6 90-52" stroke="#5a91ee" strokeWidth="2" />
      <circle cx="88" cy="52" r="4.5" fill="#fff" /><circle cx="329" cy="70" r="4.5" fill="#fff" />
      <circle cx="97" cy="211" r="4.5" fill="#fff" /><circle cx="330" cy="215" r="4.5" fill="#fff" />
    </g>
    <use href="#plane" transform="translate(60 120) scale(.42)" />
    <use href="#plane" transform="translate(358 101) scale(.42)" />
    <use href="#plane" transform="translate(210 170)" />
    <use href="#plane" transform="translate(210 136)" />
    <use href="#plane" transform="translate(210 102)" />
    <g transform="translate(210 92) scale(1 .58) rotate(45)">
      <rect width="17" height="45" x="-33" y="0" rx="3" fill="#5bbdea" />
      <rect width="17" height="65" x="-8" y="-20" rx="3" fill="#477ffd" />
      <rect width="17" height="83" x="17" y="-38" rx="3" fill="#2256d9" />
    </g>
    <g fill="none" stroke="#3c78e7" strokeWidth="4" strokeLinecap="round">
      <path d="M60 130V83m-8 8 8-8 8 8M358 69v39m-8-8 8 8 8-8" />
    </g>
  </svg>
}
