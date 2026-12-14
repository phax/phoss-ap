# Security Policy

## Supported versions

phoss AP is still in the 0.x phase, so security fixes are only provided for the latest minor version line:

| Version | Supported |
| ------- | --------- |
| 0.15.x  | Yes       |
| < 0.15  | No        |

When a new minor version is released, it replaces the previous one as the supported line.

## Reporting a vulnerability

Please do **not** report security vulnerabilities via public GitHub issues, discussions or pull requests.

Report them privately via GitHub instead:
[Report a vulnerability](https://github.com/phax/phoss-ap/security/advisories/new)
(tab "Security" of the repository, button "Report a vulnerability").

Please include:

* the affected phoss AP version(s) and the database used
* a description of the issue and its impact
* steps to reproduce, ideally a minimal message, API call or test case
* any known workaround

You will receive an answer as soon as possible.
After the issue is confirmed and fixed, a release is made and the vulnerability is disclosed via a GitHub Security Advisory.

## Hardening

See the Wiki page [Security Considerations](https://github.com/phax/phoss-ap/wiki/Security-Considerations) for recommendations on how to operate phoss AP securely.
