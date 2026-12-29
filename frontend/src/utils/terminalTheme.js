const DEFAULT_COLOR = '#667eea'

function normalizeColor(value) {
  const hex = typeof value === 'string' ? value.trim().toLowerCase() : ''
  if (/^#[0-9a-f]{3}$/.test(hex)) return '#' + [...hex.slice(1)].map(ch => ch + ch).join('')
  return /^#[0-9a-f]{6}$/.test(hex) ? hex : DEFAULT_COLOR
}

// xterm 需要具体颜色值，和面板 CSS 共用同一组混色结果，避免终端边缘出现色差。
function blend(base, color, ratio) {
  const channel = (hex, index) => parseInt(hex.slice(index, index + 2), 16)
  return '#' + [1, 3, 5].map(index => {
    const value = channel(base, index) * (1 - ratio) + channel(color, index) * ratio
    return Math.round(value).toString(16).padStart(2, '0')
  }).join('')
}

export function createTerminalTheme(value) {
  const color = normalizeColor(value)
  const background = blend('#0d1320', color, 0.1)
  const accent = blend(color, '#ffffff', 0.6)
  return {
    style: {
      '--env-color': color,
      '--terminal-bg': background,
      '--terminal-accent': accent
    },
    xterm: {
      background,
      foreground: '#e2e8f0',
      cursor: accent,
      cursorAccent: background,
      selectionBackground: accent + '50',
      selectionInactiveBackground: accent + '38',
      scrollbarSliderBackground: accent + '55',
      scrollbarSliderHoverBackground: accent + '80',
      scrollbarSliderActiveBackground: accent + 'a0'
    }
  }
}
