# Security

bubbles keeps message history, OMEMO keys, and the keys that protect them. If you find a way to get at any of these, or any other security problem, please report it privately.

## Reporting a problem

Do not open an issue, a discussion, or a pull request for it. Those are public. Use one of these instead:

- [Report it on GitHub](https://github.com/elrant/bubbles/security/advisories/new). Only you and the maintainers can see the report.
- Email [irisnk@elrant.team](mailto:irisnk@elrant.team).

Please include:

- What an attacker could do, and what they need first (for example: being a contact, running the server, or having access to the computer).
- The steps to reproduce it.
- The commit you tested, your operating system, and your XMPP server software if it matters.

Use a test account. Do not send real passwords, keys, or message history. `logs/latest.log` can contain account addresses and contacts, so redact it before you attach it.

Please keep the problem private until a fix is in `main`.

## Supported versions

bubbles is in development and has no releases yet. Only the latest commit on `main` gets security fixes.

## What to report

Examples of problems that belong here:

- Messages, OMEMO keys, or the database key saved or sent without the protection they should have.
- A message sent unencrypted when bubbles shows it as encrypted.
- An OMEMO device trusted after its fingerprint changed, or trusted without approval when the setting to approve new devices is on. With that setting off, trusting a new device on first use is expected.
- A connection that accepts a wrong certificate or continues without TLS.
- Anything a contact or a server can send that runs code, reads files, or fakes who a message is from.
- Passwords, keys, or message text in the log.

Two cases work differently:

- **Problems in a library**, such as Smack: report them to that project. Report them here too if bubbles is affected.
- **An attacker who already controls your unlocked desktop session**: they can read the keyring the same way bubbles does. bubbles cannot protect against that.
