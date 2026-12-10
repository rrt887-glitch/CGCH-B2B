/**
 * lottie-web 的轻量播放器入口（build/player/lottie_light）没有随包提供类型声明，
 * 这里补一个只包含本项目用到的最小声明，避免 vue-tsc 报 “Cannot find module”。
 */
declare module 'lottie-web/build/player/lottie_light' {
  export interface LottieAnimation {
    destroy: () => void;
    play?: () => void;
    pause?: () => void;
  }

  export interface LottieLoadParams {
    animationData?: unknown;
    autoplay?: boolean;
    container: Element;
    loop?: boolean | number;
    path?: string;
    renderer?: 'canvas' | 'html' | 'svg';
  }

  export interface LottieLight {
    loadAnimation: (params: LottieLoadParams) => LottieAnimation;
  }

  const lottie: LottieLight;
  export default lottie;
}
