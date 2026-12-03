import { describe, expect, it } from 'vitest';

import {
  fileBadgeMeta,
  formatFileSize,
  renderScriptContent,
  validateAttachmentsForChannel,
} from '../script-library-helper';

describe('script-library-helper', () => {
  it('replaces {name} with customer name or cleans punctuation when empty', () => {
    expect(
      renderScriptContent(
        '您好，{name}！这是我们的产品目录，供您参考。',
        'Alex',
      ),
    ).toBe('您好，Alex！这是我们的产品目录，供您参考。');

    expect(
      renderScriptContent('您好，{name}！这是我们的产品目录。', ''),
    ).toBe('您好！这是我们的产品目录。');

    expect(renderScriptContent('Hi {name}, here is our catalog.', '')).toBe(
      'Hi, here is our catalog.',
    );
  });

  it('formats file sizes and detects file badges accurately', () => {
    expect(formatFileSize(2.4 * 1024 * 1024)).toBe('2.4 MB');
    expect(fileBadgeMeta('产品目录.pdf', 'application/pdf').label).toBe('PDF');
    expect(fileBadgeMeta('报价单.xlsx').label).toBe('XLS');
    expect(fileBadgeMeta('实拍图.png', 'image/png').label).toBe('IMG');
  });

  it('validates WhatsApp PDF and image size limits accurately before sending', () => {
    const ok = validateAttachmentsForChannel({
      platform: 'whatsapp',
      windowOpen: true,
      attachments: [
        {
          uid: '1',
          name: '产品目录.pdf',
          size: 2.4 * 1024 * 1024,
          mimeType: 'application/pdf',
        },
      ],
    });
    expect(ok.valid).toBe(true);

    const oversizeImg = validateAttachmentsForChannel({
      platform: 'whatsapp',
      windowOpen: true,
      attachments: [
        {
          uid: 'img-1',
          name: '高清海报.png',
          size: 6 * 1024 * 1024,
          mimeType: 'image/png',
        },
      ],
    });
    expect(oversizeImg.valid).toBe(false);
    expect(oversizeImg.invalidByUid['img-1']).toContain('5MB');
    expect(oversizeImg.summaryError).toContain('高清海报.png');

    const oversizePdf = validateAttachmentsForChannel({
      platform: 'whatsapp',
      windowOpen: true,
      attachments: [
        {
          uid: 'pdf-1',
          name: '超大画册.pdf',
          size: 18 * 1024 * 1024,
          mimeType: 'application/pdf',
        },
      ],
    });
    expect(oversizePdf.valid).toBe(false);
    expect(oversizePdf.invalidByUid['pdf-1']).toContain('16MB');
  });

  it('blocks unsupported channels and pinpoints offending attachments before sending text', () => {
    const ig = validateAttachmentsForChannel({
      platform: 'instagram',
      windowOpen: true,
      attachments: [
        {
          uid: 'a1',
          name: '产品目录.pdf',
          size: 1024 * 100,
          mimeType: 'application/pdf',
        },
      ],
    });
    expect(ig.valid).toBe(false);
    expect(ig.summaryError).toContain('Instagram');
    expect(ig.summaryError).toContain('产品目录.pdf');

    const fbManaged = validateAttachmentsForChannel({
      platform: 'messenger',
      authType: 'socialapi',
      windowOpen: true,
      attachments: [{ uid: 'a2', name: '报价单.xlsx', size: 2048 }],
    });
    expect(fbManaged.valid).toBe(false);
    expect(fbManaged.invalidByUid.a2).toContain('Facebook');
  });
});
