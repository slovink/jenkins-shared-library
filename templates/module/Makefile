# Makefile - same targets locally and in Jenkins (copy into each terraform-google-* repo)
SHELL      := /bin/bash
IT_TIMEOUT ?= 90m
TEST_CASE  ?=

# TEST_CASE=TestName runs only the matching Go tests (go test -run)
RUN_FLAG := $(if $(strip $(TEST_CASE)),-run '$(TEST_CASE)',)

.PHONY: static unit integration e2e clean-reports

static:
	terraform fmt -check -recursive
	tflint --init && tflint --recursive
	for d in examples/*/; do (cd $$d && terraform init -backend=false -input=false >/dev/null && terraform validate) || exit 1; done

unit: clean-reports
	cd test && gotestsum --format testname --junitfile ../reports/unit.xml -- \
	    -tags unit -timeout 15m -parallel 8 $(RUN_FLAG) ./unit/...

integration: clean-reports
	cd test && gotestsum --format standard-verbose --junitfile ../reports/integration.xml -- \
	    -tags integration -timeout $(IT_TIMEOUT) -parallel 4 $(RUN_FLAG) ./integration/... 2>&1 | tee ../reports/integration.log; \
	exit $${PIPESTATUS[0]}

e2e: clean-reports
	@if [ ! -d test/e2e ]; then echo "No test/e2e directory: nothing to run."; exit 0; fi; \
	cd test && gotestsum --format standard-verbose --junitfile ../reports/e2e.xml -- \
	    -tags e2e -timeout $(IT_TIMEOUT) -parallel 2 $(RUN_FLAG) ./e2e/... 2>&1 | tee ../reports/e2e.log; \
	exit $${PIPESTATUS[0]}

clean-reports:
	mkdir -p reports
