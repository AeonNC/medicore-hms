# Stage 13: screen quality

**Done when:** UI-1 to UI-5 in [technical-requirements.md](../technical-requirements.md) hold, and the queue updates by
server push. `e2e/test_screens.py` is the check.

Fix once in the shared pieces, not screen by screen:

| Need | Where |
|---|---|
| Unknown address (UI-3) | A "page not found" screen replaces the redirect home |
| Titles and `noindex` (UI-5) | Title from the route, never from page content, so patient names stay out of browser history |
| Loading and error states (UI-1) | The shell shows "Loading" while first data is fetched and a "Try again" banner when a load fails |
| Field errors (UI-2) | `Input` and `Select` show the browser's message beside the field; required fields are marked instead of disabling the button |
| Server errors | Reference number on 500s, named fields on validation errors, "Reload" on edit conflicts |
| Plain labels (DS-7) | Stored codes are shown as words (`SUPER_ADMIN` as "Super admin"); medical abbreviations stay |
| Speed | Screens load on demand |
| Queue | The server tells open screens that a queue changed; polling drops to a one-minute safety net |
| Phone and tablet (UI-4, DS-8) | Layout test covers every screen, plus touch size and contrast |

No new libraries.

## Left undone

- Forms whose button depends on several things together still disable it instead of naming the field.
- Reasons asked with a browser prompt box are unchanged.
- Loading is a line of text, not a placeholder shaped like the content; empty lists do not offer a next step.
- Detail screens, keyboard-only use and screen readers are not checked.

## Found while testing

The Users screen showed only the first 50 accounts. It now has page buttons.
