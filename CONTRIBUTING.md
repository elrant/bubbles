# Contributing

Thank you for wanting to help with bubbles!
Please read this document carefully before you start.

All Contributors work under the [Unslop Guidelines](https://github.com/code-irisnk/unslop). Read them first. In short: a Human MUST understand every change and is liable for it, and a Machine (any "AI", LLM, or coding agent) works under that Human's direction. Machine-aided contributions are only allowed if fully supervised, understood, and disclosed. See the "Using a Machine" section below.

Please also follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Before you start

- Open an issue or discussion before any change that is not trivial. Agree on the design first, then write the code.
- Typo fixes and small bug fixes do not need an issue.
- Security problems do not go in issues. Report them privately to [irisnk@elrant.team](mailto:irisnk@elrant.team).
- bubbles keeps message history and OMEMO keys. Changes to `secrets/`, `store/`, and the encryption code in `xmpp/` need extra care. Explain in the pull request what you checked and how it can fail.

## Human-first paths

Machines MUST NOT change these paths. A Human writes and chooses what is in them.

- `README.md`
- Any copy the user reads in the UI, such as labels, messages, onboarding and branding
- Any icon, image, sound, or other media the project ships

A Machine MUST NOT generate media for this project: no art, images, video, or audio. Text and code only.

Everything else (the XMPP layer, the store, tests, build scripts, configuration) is open to Machine help under the Unslop rules.

## Using a Machine

If a Machine helped with your change:

1. Be able to explain every line in review, without the Machine's help.
2. Supervise it for the whole session.
3. Add a co-author trailer to every commit it touched:

   ```diff
   Signed-off-by: <Iris Nkrichronos> <irisnk@elrant.team>
   + Co-Authored-By: <Claude Sonnet 5.5> <noreply@anthropic.com>
   ```

4. Do not let it add `Signed-off-by`. Only you can certify your work.
5. Say which Machine you used and how much of the work it did, in the commit and in the pull request.
6. Open the pull request yourself. Read and cut any text the Machine wrote for it.

A maintainer can close or revert a change if you cannot explain it, or if you did not disclose Machine use. You can send it again when you can explain it.

## Setup

You need a JetBrains Runtime SDK (JBRSDK) 25 that Gradle can find. bubbles currently runs on Linux only. It stores secrets in the Secret Service keyring, so you need a keyring (GNOME Keyring, KeePassXC, or similar) and access to the session bus.

```sh
./gradlew run             # build and run (X11 / Xwayland)
./gradlew run --wayland   # run as a native Wayland window
```

The [README](README.md) has the project layout. Smack types stay in `xmpp/` and `Bubbles.kt`. The UI uses only the types in `model/`.

## Checks

Run these before you open a pull request.

```sh
./gradlew detekt   # detekt, ktlint, and Compose rules
./gradlew build    # build, and run the tests
```

CI runs the same build, plus CodeQL and Qodana. A pull request that fails them is not ready for review.

Style rules are in `.editorconfig` and `config/detekt/detekt.yml`: four-space indent, 120 columns, and KDoc on every declaration. Do not argue with the formatter. Run it.

## Pull requests

- One change per pull request.
- Write a short description: what changed and why. Link the issue if there is one.
- Add or update tests when you change behavior. Tests are in `src/test/kotlin`.
- Keep dependency changes separate. Dependabot already opens updates.
- Never put real account addresses, passwords, keys, or message history in an issue, a log, or a test. Redact `logs/latest.log` before you attach it.

## License

This project uses the GNU General Public License v3.0 (see [LICENSE](LICENSE)). When you contribute, you agree that your work is licensed under it.
