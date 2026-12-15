import React, { useState } from "react"
import { motion } from "framer-motion"
import { SectionHeading } from "./ui.jsx"

const IOS_SHOTS = [
  { src: "./screenshots/ios-v1.0.0/01_multicolour_ams.webp", label: "Multi-colour AMS setup" },
  { src: "./screenshots/ios-v1.0.0/02_gcode_preview.webp", label: "Metal 3D G-code preview" },
  { src: "./screenshots/ios-v1.0.0/03_text_engraving.webp", label: "3D text engraving" },
  { src: "./screenshots/ios-v1.0.0/04_printer_camera.webp", label: "Live printer & camera" },
  { src: "./screenshots/ios-v1.0.0/05_discover_models.webp", label: "4 model communities" },
  { src: "./screenshots/ios-v1.0.0/06_gcode_history.webp", label: "G-code archive & export" },
]

const ANDROID_SHOTS = [
  { src: "./screenshots/v1.10.2/01_customize_3d.webp", label: "Parametric 3D customizer" },
  { src: "./screenshots/v1.10.2/02_colour_picker.webp", label: "Filament colour picker" },
  { src: "./screenshots/v1.10.2/03_multicolour_ams.webp", label: "Multi-colour AMS setup" },
  { src: "./screenshots/v1.10.2/04_gcode_preview.webp", label: "Multi-colour G-code preview" },
  { src: "./screenshots/v1.10.2/05_discover_models.webp", label: "4 model communities" },
  { src: "./screenshots/v1.10.2/06_printer_control.webp", label: "Live printer & camera" },
  { src: "./screenshots/v1.10.2/07_themes.webp", label: "Light & dark themes" },
]

export default function Screenshots() {
  const [platform, setPlatform] = useState("ios")
  const shots = platform === "ios" ? IOS_SHOTS : ANDROID_SHOTS
  const aspectClass = platform === "ios" ? "aspect-[9/19.5]" : "aspect-[9/16]"

  return (
    <section id="screenshots" className="py-24 sm:py-32">
      <SectionHeading
        eyebrow="Screenshots"
        title="Made for iPhone, iPad & Android"
        sub="Customize, engrave 3D text, map AMS spools, preview multi-colour G-code, and control your printer — in warm light or sleek dark theme."
      />
      <div className="mb-10 flex justify-center px-5">
        <div
          role="tablist"
          aria-label="Screenshot platform"
          className="inline-flex rounded-full border border-ink-700 bg-ink-900/90 p-1 font-mono text-xs"
        >
          {[
            { id: "ios", label: "iPhone (iOS)" },
            { id: "android", label: "Android" },
          ].map((tab) => {
            const active = platform === tab.id
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => setPlatform(tab.id)}
                className={`rounded-full px-5 py-2 transition-colors ${
                  active
                    ? "bg-cream-50 font-semibold text-ink-950"
                    : "text-cream-500 hover:text-cream-100"
                }`}
              >
                {tab.label}
              </button>
            )
          })}
        </div>
      </div>
      <motion.div
        key={platform}
        initial={{ opacity: 0 }}
        animate={{ opacity: 1 }}
        transition={{ duration: 0.4 }}
        className="rail flex snap-x snap-mandatory gap-6 overflow-x-auto px-[max(1.25rem,calc((100vw-72rem)/2))] pb-6"
      >
        {shots.map((s, i) => (
          <motion.figure
            key={s.src}
            initial={{ opacity: 0, y: 24, rotate: i % 2 ? 1 : -1 }}
            whileInView={{ opacity: 1, y: 0, rotate: 0 }}
            viewport={{ once: true, margin: "-40px" }}
            transition={{ duration: 0.5, delay: (i % 4) * 0.06, ease: [0.22, 1, 0.36, 1] }}
            className="w-[245px] shrink-0 snap-center sm:w-[275px]"
          >
            <div className="overflow-hidden rounded-[2rem] border border-ink-700 bg-ink-900 shadow-[0_25px_70px_-20px_rgba(0,0,0,0.85)] transition-transform duration-300 hover:-translate-y-2 hover:border-ember-500/40">
              <img
                src={s.src}
                alt={`SlicePilot ${platform === "ios" ? "iOS" : "Android"} — ${s.label}`}
                loading="lazy"
                className={`${aspectClass} w-full object-cover`}
              />
            </div>
            <figcaption className="mt-4 text-center font-mono text-xs uppercase tracking-widest text-cream-500">
              {s.label}
            </figcaption>
          </motion.figure>
        ))}
      </motion.div>
    </section>
  )
}
