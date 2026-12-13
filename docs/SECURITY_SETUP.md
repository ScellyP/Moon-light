# Security setup for the repository

Most of this is a one-time click in the repository's **Settings**. The files `.github/workflows/codeql.yml`,
`.github/dependabot.yml` and `SECURITY.md` are already in the repo; they start working once pushed.

## Settings to turn on (Settings > Code security)

1. **Private vulnerability reporting**: Enable. (Makes the "Report a vulnerability" button in `SECURITY.md` work.)
2. **Dependabot alerts** and **Dependabot security updates**: Enable.
3. **Secret scanning** and **Push protection**: Enable. Push protection stops a push that contains a key or token.
4. **Code scanning**: nothing to enable; `codeql.yml` reports under Security > Code scanning.

## Branch protection (Settings > Branches > Add rule for `master`)

- Block force pushes and branch deletion (the defaults of "Restrict deletions" and "Block force pushes").
- Do not require pull requests or status checks unless you want them: builds only run for `Release vX.Y.Z` commits, so a
  required check would block ordinary pushes.

## Actions (Settings > Actions > General)

- Workflow permissions: **Read repository contents** by default (the release workflow asks for write access by itself).
- Allow actions from GitHub and verified creators only, if you do not use others.

## Secrets and signing

- The four `ANDROID_KEYSTORE_*` / `ANDROID_KEY_*` secrets and the `TESTING_*` ones are only used by the build workflows.
- Keep an offline copy of the release keystore and its passwords. Losing the key means installed phones can never be updated.
- If a secret may have leaked: create a new keystore only as a last resort (phones then need a reinstall), and change the
  GitHub secret immediately.

## Third-party GitHub Apps

Before installing an app, read the permissions on its install page. Prefer **Only select repositories** over
**All repositories**, and be wary of "Administration" and "Read and write access to code". Review installed apps under
Settings > Applications and remove ones you no longer use. Everything above works without any outside app.

## Account

Turn on two-factor authentication for the GitHub account and use a passkey or an authenticator app.
