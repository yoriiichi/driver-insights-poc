.PHONY: run test demo clean

run:            ## build and start the whole POC (db + extractor + app)
	docker compose up --build

test:           ## extractor unit tests (Java tests: cd app && mvn test)
	cd extractor && python -m pytest tests/ -q

demo:           ## end-to-end demo via curl (requires `make run` in another terminal)
	bash scripts/demo.sh

clean:
	docker compose down -v
