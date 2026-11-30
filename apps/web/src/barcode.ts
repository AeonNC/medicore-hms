/** Code 39: nine elements per character, bar and space alternating, w = wide. Only what a sample number can contain. */
const CODE39: Record<string, string> = {
  '0': 'nnnwwnwnn', '1': 'wnnwnnnnw', '2': 'nnwwnnnnw', '3': 'wnwwnnnnn', '4': 'nnnwwnnnw', '5': 'wnnwwnnnn', '6': 'nnwwwnnnn',
  '7': 'nnnwnnwnw', '8': 'wnnwnnwnn', '9': 'nnwwnnwnn', A: 'wnnnnwnnw', B: 'nnwnnwnnw', L: 'nnwnnnnww', '-': 'nwnnnnwnw',
  '/': 'nwnwnnnwn', '*': 'nwnnwnwnn',
}

/** The bars of a label as [x, width] pairs, including the start and stop characters. */
export function code39(text: string) {
  const bars: [number, number][] = []
  let x = 0
  for (const char of `*${text}*`) {
    const pattern = CODE39[char]
    if (!pattern) throw new Error(`Cannot print "${char}" on a barcode`)
    for (let i = 0; i < pattern.length; i++) {
      const width = pattern[i] === 'w' ? 3 : 1
      if (i % 2 === 0) bars.push([x, width])
      x += width
    }
    x += 1 // gap between characters
  }
  return { bars, width: x }
}

/** Opens a print dialog for a sample label. Built with DOM calls only: the window shares this origin. */
export function printSampleLabel(sampleNumber: string, lines: string[]) {
  const w = window.open('', '_blank', 'width=420,height=260')
  if (!w) return
  const doc = w.document
  doc.body.style.cssText = 'font-family:sans-serif;padding:8px;font-size:12px'
  const { bars, width } = code39(sampleNumber)
  const ns = 'http://www.w3.org/2000/svg'
  const svg = doc.createElementNS(ns, 'svg')
  svg.setAttribute('viewBox', `0 0 ${width} 40`)
  svg.setAttribute('preserveAspectRatio', 'none')
  svg.setAttribute('style', 'width:100%;height:56px')
  for (const [x, barWidth] of bars) {
    const rect = doc.createElementNS(ns, 'rect')
    rect.setAttribute('x', String(x))
    rect.setAttribute('width', String(barWidth))
    rect.setAttribute('height', '40')
    svg.appendChild(rect)
  }
  doc.body.appendChild(svg)
  for (const text of [sampleNumber, ...lines]) {
    const div = doc.createElement('div')
    div.textContent = text
    doc.body.appendChild(div)
  }
  w.print()
  w.close()
}
