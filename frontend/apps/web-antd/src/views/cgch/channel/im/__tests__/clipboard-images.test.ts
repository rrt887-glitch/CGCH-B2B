import { describe, expect, it } from 'vitest';

import { clipboardImageFiles } from '../clipboard-images';

function imageFile(name = 'image.png') {
  return new File([new Uint8Array([1, 2, 3])], name, { type: 'image/png' });
}

describe('clipboardImageFiles', () => {
  it('取 items 里的图片（截图粘贴的常见形态）', () => {
    const file = imageFile();
    const data = {
      items: [
        { kind: 'string', type: 'text/plain' },
        { kind: 'file', type: 'image/png', getAsFile: () => file },
      ],
    };
    expect(clipboardImageFiles(data)).toEqual([file]);
  });

  it('items 没有时退回 files', () => {
    const file = imageFile('screenshot.png');
    expect(clipboardImageFiles({ files: [file] })).toEqual([file]);
  });

  it('只粘贴文字时返回空数组（保持默认粘贴行为）', () => {
    const data = {
      items: [{ kind: 'string', type: 'text/plain' }],
      files: [] as File[],
    };
    expect(clipboardImageFiles(data)).toEqual([]);
  });

  it('忽略非图片文件', () => {
    const pdf = new File([new Uint8Array([1])], 'a.pdf', {
      type: 'application/pdf',
    });
    expect(clipboardImageFiles({ files: [pdf] })).toEqual([]);
  });

  it('同一张图重复出现时去重', () => {
    const file = imageFile();
    const data = {
      items: [{ kind: 'file', type: 'image/png', getAsFile: () => file }],
      files: [file],
    };
    expect(clipboardImageFiles(data)).toHaveLength(1);
  });

  it('空输入安全', () => {
    expect(clipboardImageFiles(null)).toEqual([]);
    expect(clipboardImageFiles({})).toEqual([]);
  });
});
