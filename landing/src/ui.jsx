import React from "react"
import { APP_STORE_URL, PLAY_URL } from "./seoData.js"

export { APP_STORE_URL, PLAY_URL }

export function AppStoreButton({ className = "", compact = false }) {
  return (
    <a
      href={APP_STORE_URL}
      target="_blank"
      rel="noreferrer"
      className={`group inline-flex items-center gap-3 whitespace-nowrap rounded-xl bg-cream-50 px-5 py-3 text-ink-950 font-semibold transition-all hover:scale-[1.03] hover:shadow-[0_0_40px_rgba(245,158,46,0.35)] ${className}`}
    >
      <svg viewBox="0 0 24 24" className={compact ? "h-4 w-4 shrink-0" : "h-6 w-6 shrink-0"} fill="currentColor" aria-hidden="true">
        <path d="M18.71 19.5c-.83 1.24-1.71 2.45-3.05 2.47-1.34.03-1.77-.79-3.29-.79-1.53 0-2 .77-3.27.82-1.31.05-2.3-1.32-3.14-2.53C4.25 17 2.94 12.45 4.7 9.39c.87-1.52 2.43-2.48 4.12-2.51 1.28-.02 2.5.87 3.29.87.78 0 2.26-1.07 3.81-.91.65.03 2.47.26 3.64 1.98-.09.06-2.17 1.28-2.15 3.81.03 3.02 2.65 4.03 2.68 4.04-.03.07-.42 1.44-1.38 2.83ZM15.96 6.33c.68-.82 1.14-1.97 1.01-3.11-.98.04-2.17.65-2.87 1.47-.63.72-1.18 1.89-1.03 3 .11.01.21.02.32.02.98 0 1.99-.56 2.57-1.38Z" />
      </svg>
      {compact ? (
        <span className="font-display">App Store</span>
      ) : (
        <span className="text-left leading-tight">
          <span className="block text-[10px] font-medium uppercase tracking-widest opacity-60">Download on the</span>
          <span className="block font-display text-base">App Store</span>
        </span>
      )}
    </a>
  )
}

export function PlayButton({ className = "", compact = false, variant = "solid" }) {
  const style =
    variant === "outline"
      ? "border border-ink-600 bg-ink-900/90 text-cream-50 hover:border-ember-400/60 hover:bg-ink-800 hover:shadow-[0_0_32px_rgba(245,158,46,0.2)]"
      : "bg-cream-50 text-ink-950 hover:shadow-[0_0_40px_rgba(245,158,46,0.35)]"
  return (
    <a
      href={PLAY_URL}
      target="_blank"
      rel="noreferrer"
      className={`group inline-flex items-center gap-3 whitespace-nowrap rounded-xl px-5 py-3 font-semibold transition-all hover:scale-[1.03] ${style} ${className}`}
    >
      <svg viewBox="0 0 24 24" className={compact ? "h-4 w-4 shrink-0" : "h-6 w-6 shrink-0"} fill="currentColor" aria-hidden="true">
        <path d="M3.6 1.8 13.7 12 3.6 22.2c-.4-.2-.6-.6-.6-1.1V2.9c0-.5.2-.9.6-1.1Zm11.4 11.5 2.9 3-9.6 5.5 6.7-8.5Zm0-2.6L8.3 2.2l9.6 5.5-2.9 3Zm4.3-.9 2.6 1.5c.9.5.9 1.4 0 1.9l-2.6 1.5-3.2-2.9 3.2-2Z" />
      </svg>
      {compact ? (
        <span className="font-display">Google Play</span>
      ) : (
        <span className="text-left leading-tight">
          <span className="block text-[10px] font-medium uppercase tracking-widest opacity-60">Get it on</span>
          <span className="block font-display text-base">Google Play</span>
        </span>
      )}
    </a>
  )
}

export function PhoneMockup({ src, alt, className = "" }) {
  return (
    <div
      className={`relative aspect-[9/19.5] w-full overflow-hidden rounded-[2rem] border border-ink-600 bg-black shadow-[0_25px_80px_-20px_rgba(0,0,0,0.9)] ${className}`}
    >
      <div className="absolute left-1/2 top-2 z-10 h-5 w-24 -translate-x-1/2 rounded-full bg-black" />
      <img src={src} alt={alt} loading="lazy" className="h-full w-full object-cover object-top" />
    </div>
  )
}

export function SectionHeading({ eyebrow, title, sub }) {
  return (
    <div className="mx-auto mb-14 max-w-2xl text-center">
      <p className="mb-3 font-mono text-xs uppercase tracking-[0.3em] text-ember-400">{eyebrow}</p>
      <h2 className="font-display text-3xl font-bold text-cream-50 sm:text-4xl md:text-5xl">{title}</h2>
      {sub && <p className="mt-4 text-cream-500 text-base sm:text-lg">{sub}</p>}
    </div>
  )
}
