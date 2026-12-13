.PHONY: up up-lite down test smoke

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
