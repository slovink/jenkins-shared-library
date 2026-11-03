# jenkins-shared-library (`slovink-terratest`)

Shared Jenkins pipeline for every `terraform-google-*` module (Terratest plan, Sections 10-12).
Jenkins loads it from `https://github.com/slovink/jenkins-shared-library.git` at tag `v1`
(JCasC in `cicd/jenkins/values.yaml`), so **push this directory as the root of that repo**:

```bash
cp -r cicd/jenkins-shared-library /tmp/jsl && cd /tmp/jsl
git init -b main && git add . && git commit -m "slovink-terratest shared library v1"
git remote add origin https://github.com/slovink/jenkins-shared-library.git
git push -u origin main && git tag v1 && git push origin v1
```

Treat `v1` as a moving major tag (`git tag -f v1 && git push -f origin v1`) or bump it to `v2` for breaking changes.
Protect `v*` tags in GitHub.

| Path | Purpose |
|---|---|
| `vars/terratestPipeline.groovy` | The pipeline: static → unit (plan) → integration (apply, inside `lock(gcp-terratest-slot)`), JUnit, Slack, E2E trigger on tags |
| `ci/Dockerfile` | Agent image (Terraform 1.9.5, tflint, gcloud, kubectl, Go, gotestsum) |
| `ci/janitor.sh` | Deletes `tt-*` resources older than 6 h, in dependency order |
| `jobs/janitor.Jenkinsfile` | `terratest-janitor` job (every 6 h) |
| `templates/module/` | `Jenkinsfile` + `Makefile` to copy into each module repo |

## Use in a module repo

Copy `templates/module/Jenkinsfile` and `templates/module/Makefile` into the repo root, add `test.yml`
and `test/` (plan Section 4-7), and push. The `slovink` org folder discovers the repo automatically.

Build parameters: `SUITE` (auto/unit/integration/all), `TEST_CASE`, `SKIP_TEARDOWN`.
Integration runs on `main`, tags, the nightly timer, `SUITE=integration|all`, PRs labelled
`run-integration`, or a commit message containing `[integration]`.

Differences from the PDF: agents are Kubernetes pods (`inheritFrom 'terratest'`), not Docker, because
Jenkins runs on GKE. Slack and E2E-trigger failures never fail the build. `SUITE` defaults to `auto` on
the first build of a new branch.
