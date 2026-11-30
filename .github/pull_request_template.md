## Summary

<!-- What does this change do, and why? -->

## Test results

<!-- Paste the result of ./mvnw -B clean verify -Pit, or link the Jenkins build -->

## Checklist

- [ ] `./mvnw -B clean verify -Pit` is green; no test was weakened and the JaCoCo gate is unchanged
- [ ] New domain logic has a test that was written first (`test:` commit before `feat:` commit)
- [ ] An ADR in `docs/adr/` was added or updated if the change is architectural
- [ ] No secrets: no `.env`, key file, password or token is part of the diff
- [ ] Commit messages follow Conventional Commits (`feat:`, `fix:`, `test:`, `docs:`, `chore:`, `ci:`)
- [ ] `PROGRESS.md` is updated if a phase or a deviation from the spec is affected
