# Security Policy

## Supported Versions

SmartTijara does not currently publish formal supported releases. Security fixes
target the `main` branch. Deployments should incorporate fixes from `main` after
running the application and infrastructure checks for their environment.

## Reporting a Vulnerability

Use the repository's [private vulnerability reporting page](https://github.com/ayoubkad/SmartTijara/security/advisories/new)
when GitHub private reporting is enabled. Reports and remediation discussion
should remain in a private Security Advisory until disclosure is coordinated.
See [GitHub's reporting instructions](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/report-privately).

If private reporting is unavailable, ask the repository maintainer for a private
reporting channel. A public issue may ask only for contact instructions; do not
include vulnerability details, proof of concept, credentials, or affected data.
No private security email is currently published by this project.

Include the affected commit or deployment version, component and endpoint,
impact, prerequisites, reproducible steps, and a minimal proof of concept using
synthetic data. Redact credentials and customer information from any evidence.

The acknowledgement target is seven calendar days. This is a best-effort target,
not a guaranteed response or remediation deadline. If there is no response,
follow up through the same private channel. Coordinate public disclosure with
the maintainer so a fix and deployment guidance can be prepared. Do not access
other tenants' data, disrupt production, or continue testing beyond what is
necessary to demonstrate the issue safely.

## Scope

This policy covers the SmartTijara API Gateway, password and Google
authentication, session cookies and CSRF protection, tenant isolation, the AI
service, web dashboard, WhatsApp and internal webhook security, and repository
infrastructure and CI configuration. For vulnerabilities in external providers
or dependencies, also follow the relevant upstream project's security policy.

## Secrets

Do not include real tokens, passwords, API keys, webhook or internal service
secrets, or customer data in GitHub issues or logs. Supply secrets through the
deployment environment or a secret manager; `.env.example` must contain only
documented placeholders. If a credential has been exposed, revoke or rotate it
and inspect affected systems. Removing it from the current tree does not erase
copies in Git history, logs, caches, or existing deployments.
