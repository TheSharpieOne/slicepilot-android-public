import React, { useEffect, useState } from "react"
import { motion } from "framer-motion"
import { AppStoreButton, PlayButton } from "./ui.jsx"

const LINKS = [
  { href: "#features", label: "Features" },
  { href: "#how", label: "Demo" },
  { href: "#screenshots", label: "Screenshots" },
  { href: "#faq", label: "FAQ" },
]

export default function Nav() {
  const [scrolled, setScrolled] = useState(false)
  useEffect(() => {
    const onScroll = () => setScrolled(window.scrollY > 24)
    onScroll()
    window.addEventListener("scroll", onScroll, { passive: true })
    return () => window.removeEventListener("scroll", onScroll)
  }, [])

  return (
    <motion.header
      initial={{ y: -60, opacity: 0 }}
      animate={{ y: 0, opacity: 1 }}
      transition={{ duration: 0.6, ease: "easeOut" }}
      className={`fixed inset-x-0 top-0 z-50 transition-all duration-300 ${
        scrolled ? "border-b border-ink-700 bg-ink-950/80 backdrop-blur-xl" : ""
      }`}
    >
      <nav className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-2 px-4 sm:px-5">
        <a href="#top" className="flex shrink-0 items-center gap-2 sm:gap-2.5">
          <img src="./icon-512.png" alt="SlicePilot" className="h-7 w-7 rounded-lg sm:h-8 sm:w-8" />
          <span className="font-display text-base font-bold tracking-tight text-cream-50 sm:text-lg">
            Slice<span className="text-ember-400">Pilot</span>
          </span>
        </a>
        <div className="hidden items-center gap-8 md:flex">
          {LINKS.map((l) => (
            <a
              key={l.href}
              href={l.href}
              className="text-sm text-cream-500 transition-colors hover:text-cream-50"
            >
              {l.label}
            </a>
          ))}
        </div>
        <div className="flex items-center gap-1.5 sm:gap-2">
          <AppStoreButton compact className="gap-1.5! px-2.5! py-1.5! text-xs! sm:gap-2! sm:px-3.5! sm:py-2! sm:text-sm!" />
          <PlayButton compact variant="outline" className="gap-1.5! px-2.5! py-1.5! text-xs! sm:gap-2! sm:px-3.5! sm:py-2! sm:text-sm!" />
        </div>
      </nav>
    </motion.header>
  )
}
