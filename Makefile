.PHONY: up up-lite down test smoke ops-e2e chaos-e2e

up:
	docker compose --profile full up -d --build

up-lite:
	BANKFAKE_PROFILE=lite docker compose --profile lite up -d --build

down:
	docker compose --profile '*' down

test:
	mvn -B test

smoke:
	scripts/smoke-e2e.sh full

ops-e2e:
	scripts/ops-e2e.sh full

chaos-e2e:
	scripts/chaos-e2e.sh full
