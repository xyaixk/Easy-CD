export function groupNavIcon(name, navIcon) {
  return navIcon?.trim() || Array.from(name.trim())[0] || '?'
}

export function isValidNavIcon(value) {
  const icon = value.trim()
  return !icon || /^[\p{Script=Han}A-Za-z0-9]{1,4}$/u.test(icon)
}

export function currentGroupKey(sections, top, atBottom) {
  if (atBottom) return sections.at(-1)?.key
  let active = sections[0]?.key
  for (const section of sections) {
    if (section.top > top) break
    active = section.key
  }
  return active
}
