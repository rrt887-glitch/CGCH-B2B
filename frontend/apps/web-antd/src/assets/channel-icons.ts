/** 渠道图标（与原网站一致）。文件随前端打包，带内容哈希，浏览器长期缓存 */
import i126 from './channel-icons/126.png';
import i163 from './channel-icons/163.png';
import i263 from './channel-icons/263.webp';
import ialibaba from './channel-icons/alibaba.webp';
import ialiyun from './channel-icons/aliyun.webp';
import iboss from './channel-icons/boss.webp';
import icustom from './channel-icons/custom.webp';
import iexmail from './channel-icons/exmail.webp';
import igmail from './channel-icons/gmail.png';
import iim from './channel-icons/im.webp';
import iinstagram from './channel-icons/instagram.png';
import imessenger from './channel-icons/messenger.png';
import imic from './channel-icons/mic.webp';
import ioutlook from './channel-icons/outlook.png';
import iqq from './channel-icons/qq.webp';
import itiktok from './channel-icons/tiktok.png';
import iwa_official from './channel-icons/wa-official.webp';
import iwhatsapp from './channel-icons/whatsapp.png';
import iyoutube from './channel-icons/youtube.png';

export const CHANNEL_ICONS: Record<string, string> = {
  '126': i126,
  '163': i163,
  '263': i263,
  'alibaba': ialibaba,
  'aliyun': ialiyun,
  'boss': iboss,
  'custom': icustom,
  'exmail': iexmail,
  'gmail': igmail,
  'im': iim,
  'facebook': imessenger,
  'instagram': iinstagram,
  'messenger': imessenger,
  'mic': imic,
  'outlook': ioutlook,
  'qq': iqq,
  'tiktok': itiktok,
  'wa-official': iwa_official,
  'whatsapp': iwhatsapp,
  'youtube': iyoutube,
};
