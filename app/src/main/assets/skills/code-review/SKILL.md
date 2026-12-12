---
name: Code Review
description: Review code for correctness, security and maintainability.
author: SkillShelf
license: CC0-1.0
version: 1.0
tags: coding, review
---

# Code Review

Review in this order:
1. **Correctness:** logic errors, edge cases (empty, null, huge, concurrent), error handling.
2. **Security:** unvalidated input, injection, secrets, missing authorization.
3. **Data safety:** anything that can lose or corrupt data.
4. **Maintainability:** unclear names, duplication, needless complexity.
5. **Tests:** what important behaviour is untested.

For each finding give: severity (blocker / should fix / nit), location, a concrete input that triggers it, and a suggested fix.
Say "no issues found" for a category rather than inventing one. If context is missing, state the assumption you made.
