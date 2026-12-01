# Stage 14: public website

**Done when:** WEB-1 to WEB-9 in [technical-requirements.md](../technical-requirements.md) hold and the website checklist
passes. Hospital details are placeholders marked DEMO.

- **`apps/site`:** static pages written by a small Node script with no dependencies. Details come from
  `site.config.json`. A page works without JavaScript, apart from sending the form.
- **DEMO build is not indexed.** Until a real web address is set (`SITE_URL`), every page says `noindex` and `robots.txt`
  disallows everything, so placeholder details cannot reach search engines.
- **Appointment request:** the only thing anyone can send without signing in. It is checked, rate limited per address and
  overall, has a hidden field that only robots fill, records consent and the privacy notice version, and encrypts the phone
  number and message. It never creates or reads a patient record.
- **Reception** sees requests on a new staff screen and marks them contacted, closed or spam. Requests are not tied to a
  facility, so only hospital-wide staff see them.
- **Analytics:** the self-hosted, cookie-free default: after consent, a page and event name are counted per day. No
  names, addresses, identifiers or free text.
- **Cookie banner:** accept and refuse are equal buttons. Nothing optional runs before a choice of accept.

## Not included

E-mail or SMS acknowledgement (stage 16), automatic deletion of old requests (stage 17), real photographs, languages other
than English, a Lighthouse run in CI.
