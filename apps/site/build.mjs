// Writes the public website to dist/ as plain files. No dependencies.
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const dist = join(here, 'dist')
const site = JSON.parse(readFileSync(join(here, 'site.config.json'), 'utf8'))
// Until a real web address is given, nothing is offered to search engines: the details are placeholders.
const address = (process.env.SITE_URL || site.url).replace(/\/$/, '')
const indexable = Boolean(address) && !site.demo
const base = address || 'https://demo.example.org'

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c])
const cta = (extra = '') => `<a class="button ${extra}" href="/contact/" data-cta>Request an appointment</a>`
const services = (list) => `<ul class="cards">${list.map(([name, text]) => `<li><h3>${esc(name)}</h3><p>${esc(text)}</p></li>`).join('')}</ul>`
const urgent = '<p class="notice">In an emergency, call <a href="tel:112">112</a> or go to the nearest hospital. Do not use this website.</p>'

const form = `
<form id="request" method="post" action="/contact/" novalidate>
  <p class="alert" role="alert" hidden></p>
  <label>Your name<input name="name" required maxlength="100" autocomplete="name"></label>
  <label>Phone number<input name="phone" type="tel" required maxlength="20" pattern="[0-9+ \\(\\)\\-]{10,20}" autocomplete="tel"
    data-hint="Enter a phone number with at least 10 digits."></label>
  <label>Service (optional)<select name="service"><option value="">Not sure</option>
    ${site.services.map(([name]) => `<option>${esc(name)}</option>`).join('')}</select></label>
  <label>Preferred date (optional)<input name="preferredDate" type="date"></label>
  <label>Message (optional)<textarea name="message" rows="3" maxlength="500"></textarea></label>
  <p class="small">Do not write medical details here. We will ask on the phone.</p>
  <label class="trap" aria-hidden="true">Leave this empty<input name="website" tabindex="-1" autocomplete="off"></label>
  <label class="check"><input name="consent" type="checkbox" required data-hint="Tick the box so that we may phone you.">
    <span>You may phone me about this request. I have read the <a href="/privacy/">privacy policy</a>.</span></label>
  <button class="button" type="submit" disabled>Send request</button>
  <noscript><p class="notice">Sending this form needs JavaScript. Please phone us instead.</p></noscript>
</form>`

const draft = '<p class="notice">Draft wording. It must be checked by a lawyer before the website is used.</p>'

/** @type {{path: string, file?: string, title: string, description: string, body: string, listed?: boolean, sticky?: boolean}[]} */
const pages = [
  {
    path: '/', listed: true, title: 'Doctors, tests and hospital care',
    description: `${site.name}: outpatient clinics, emergency care, tests and inpatient care. Ask for an appointment online.`,
    body: `<h1>Care from doctors and nurses, close to you</h1>
      <p>Ask for an appointment and our reception will phone you to fix the time.</p>
      <p>${cta()}</p>${urgent}
      <h2>What we do</h2>${services(site.services.slice(0, 4))}<p><a class="link" href="/services/">See all services</a></p>`,
  },
  {
    path: '/services/', listed: true, title: 'Services',
    description: `Services at ${site.name}: clinics, emergency, wards, surgery, laboratory, scans, pharmacy, blood bank and ambulance.`,
    body: `<h1>Services</h1>${services(site.services)}<p>${cta()}</p>${urgent}`,
  },
  {
    path: '/contact/', listed: true, sticky: false, title: 'Contact and appointment request',
    description: `Phone, address and opening hours of ${site.name}, and a form to ask for an appointment.`,
    body: `<h1>Ask for an appointment</h1>${urgent}${form}
      <h2>Contact</h2><address>${esc(site.address)}<br>Phone: ${esc(site.phone)}<br>
      Email: <a class="link" href="mailto:${esc(site.email)}">${esc(site.email)}</a><br>${esc(site.hours)}</address>`,
  },
  {
    path: '/thank-you/', title: 'Request received',
    description: 'Your appointment request has been received.',
    body: `<h1>Thank you. We have your request.</h1><p>Reception will phone you to fix the time. It is not booked until we have spoken.</p>
      ${urgent}<p><a class="link" href="/">Back to the home page</a></p>`,
  },
  {
    path: '/privacy/', listed: true, title: 'Privacy policy',
    description: `What ${site.name} collects through this website, why, and your choices.`,
    body: `<h1>Privacy policy</h1>${draft}
      <h2>What we collect</h2><p>If you send the appointment form: your name and phone number, and anything you add (service, preferred
      date, message). Phone numbers and messages are stored encrypted.</p>
      <h2>Why</h2><p>Only to phone you about your request. We do not sell it or use it for advertising.</p>
      <h2>Counting visits</h2><p>If you accept, we count how often each page is opened and the request button is used. We do not set
      cookies, and we do not record who you are. If you refuse, nothing is counted. You can change your choice with “Cookie choice”
      at the bottom of any page.</p>
      <h2>Your rights</h2><p>You can ask to see, correct or delete what you sent, or withdraw your consent. Write to
      <a class="link" href="mailto:${esc(site.email)}">${esc(site.email)}</a>.</p>
      <h2>How long we keep it</h2><p>To be decided by the hospital.</p>`,
  },
  {
    path: '/terms/', listed: true, title: 'Terms of use',
    description: `The terms for using the website of ${site.name}.`,
    body: `<h1>Terms of use</h1>${draft}
      <p>This website gives general information. It is not medical advice.</p>
      <p>Sending the form asks for an appointment. It does not book one; reception confirms by phone.</p>
      <p>Do not use this website in an emergency.</p>
      <p>Please give true details and do not send the form for someone who has not agreed.</p>`,
  },
  {
    path: '/404.html', file: '404.html', title: 'Page not found',
    description: 'There is no page at this address.',
    body: '<h1>Page not found</h1><p>There is no page at this address.</p><p><a class="button" href="/">Go to the home page</a></p>',
  },
]

function page(p) {
  const title = `${p.title} · ${site.name}`
  const url = base + p.path
  const robots = indexable && p.listed ? 'index, follow' : 'noindex, nofollow'
  const sticky = p.sticky !== false && p.listed ? `<div class="sticky">${cta('wide')}</div>` : ''
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'self'; form-action 'self'; base-uri 'self'">
<title>${esc(title)}</title>
<meta name="description" content="${esc(p.description)}">
<meta name="robots" content="${robots}">
<link rel="canonical" href="${esc(url)}">
<meta property="og:type" content="website">
<meta property="og:title" content="${esc(title)}">
<meta property="og:description" content="${esc(p.description)}">
<meta property="og:url" content="${esc(url)}">
<meta property="og:image" content="${esc(base)}/og.png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta name="twitter:card" content="summary_large_image">
<link rel="icon" href="/favicon.svg" type="image/svg+xml">
<link rel="icon" href="/favicon.ico" sizes="32x32">
<link rel="apple-touch-icon" href="/apple-touch-icon.png">
<link rel="manifest" href="/site.webmanifest">
<link rel="stylesheet" href="/site.css">
<script src="/site.js" defer></script>
</head>
<body data-page="${p.path}" data-notice="${esc(site.noticeVersion)}">
<a class="skip" href="#main">Skip to the content</a>
<header>
  <a class="brand" href="/"><img src="/favicon.svg" alt="" width="32" height="32">${esc(site.name)}</a>
  <nav aria-label="Main"><a href="/services/">Services</a><a href="/contact/">Contact</a></nav>
</header>
${site.demo ? '<p class="demo">DEMO website. The name, contacts and services are placeholders.</p>' : ''}
<main id="main">${p.body}</main>
<footer>
  <a href="/privacy/">Privacy policy</a><a href="/terms/">Terms</a><button type="button" id="choice">Cookie choice</button>
  <p>${esc(site.name)}</p>
</footer>
${sticky}
<section id="consent" aria-label="Cookie choice" hidden>
  <p>May we count which pages are visited? No cookies, nothing about who you are. <a href="/privacy/">Privacy policy</a></p>
  <div><button class="button" type="button" data-consent="yes">Accept</button>
  <button class="button" type="button" data-consent="no">Refuse</button></div>
</section>
</body>
</html>
`
}

rmSync(dist, { recursive: true, force: true })
mkdirSync(dist, { recursive: true })
cpSync(join(here, 'static'), dist, { recursive: true })
for (const p of pages) {
  const file = join(dist, p.file ?? join(p.path, 'index.html'))
  mkdirSync(dirname(file), { recursive: true })
  writeFileSync(file, page(p))
}
writeFileSync(join(dist, 'robots.txt'), indexable ? `User-agent: *\nAllow: /\nSitemap: ${base}/sitemap.xml\n` : 'User-agent: *\nDisallow: /\n')
writeFileSync(join(dist, 'sitemap.xml'), `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${pages.filter((p) => p.listed).map((p) => `  <url><loc>${esc(base + p.path)}</loc></url>`).join('\n')}
</urlset>
`)
writeFileSync(join(dist, 'site.webmanifest'), JSON.stringify({
  name: site.name,
  icons: [192, 512].map((n) => ({ src: `/icon-${n}.png`, sizes: `${n}x${n}`, type: 'image/png' })),
  theme_color: '#0b6bcb',
  background_color: '#ffffff',
  display: 'browser',
}, null, 2))
console.log(`Wrote ${pages.length} pages to ${dist}${indexable ? '' : ' (not indexable: DEMO or no SITE_URL)'}`)
