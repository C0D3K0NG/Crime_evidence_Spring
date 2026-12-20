"use client";

import { DotLottieReact, setWasmUrl } from '@lottiefiles/dotlottie-react';

// K5 / D-107: load the renderer's WebAssembly from this origin (copied into public/ by scripts/copy-dotlottie-wasm.mjs
// on every build) instead of the jsDelivr/unpkg default, which the Content-Security-Policy blocks.
setWasmUrl('/dotlottie-player.wasm');

interface LottieLoaderProps {
  size?: number;
  className?: string;
}

export default function LottieLoader({ size = 120, className = "" }: LottieLoaderProps) {
  return (
    <div
      className={`flex items-center justify-center ${className}`}
      style={{ width: size, height: size }}
    >
      <DotLottieReact
        src="/loading.lottie"
        loop
        autoplay
        style={{ width: '100%', height: '100%' }}
      />
    </div>
  );
}
