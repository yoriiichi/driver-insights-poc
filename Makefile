.PHONY: run run-milvus test test-milvus demo clean

run:            ## build and start the POC on pgvector (db + extractor + app)
	docker compose up --build

run-milvus:     ## same POC served by Milvus (adds the milvus container)
	VECTORSTORE_MODE=milvus docker compose --profile milvus up --build

test:           ## extractor unit tests (Java tests: cd app && mvn test)
	cd extractor && python -m pytest tests/ -q

test-milvus:    ## Java tests incl. the Testcontainers Milvus integration test
	cd app && mvn test -Pmilvus-it

demo:           ## end-to-end demo via curl (requires `make run` in another terminal)
	bash scripts/demo.sh

clean:
	docker compose --profile milvus down -v
