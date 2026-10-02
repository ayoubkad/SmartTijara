# Development diagnostics

Run these manually against disposable development resources. They are not
production entry points or automated test suites.

- `reproduce_chat_validation.py`: standalone synthetic Pydantic validation and
  session-key reproduction. Run with the AI service Python environment from
  the repository root: `python scripts/debug/reproduce_chat_validation.py`.
- `redis_set_nx.py`: checks Redis `SET NX PX` and removes its unique temporary
  key. Set `REDIS_URL` in the environment, then run with the AI service Python
  environment: `python scripts/debug/redis_set_nx.py`. Do not put credentials in
  shell history or shared logs.
- `test_serialize.java`: standalone Jackson snake-case serialization probe.
  Supply the gateway's Jackson dependencies on the Java classpath when running
  it. The filename matches the Java class declaration.

The root `ci_full_test.sh` and `run_fastapi_tests.sh` remain intentional global
entry points. Source-rewriting `fix_*`/`patch_*` scripts, fixed-tenant HTTP probes,
the empty database probe, and the unrelated QuickPizza load-test example were
removed after reference checks. They were one-off helpers rather than supported
maintenance procedures. Generated cookie jars, patch exports, TypeScript build
caches, and Playwright CLI traces are ignored.
