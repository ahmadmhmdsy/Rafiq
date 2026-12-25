# Contract fixtures

Don't copy the server's JSON files here. The unit tests read them straight from
`contracts/fixtures/` at the root of the repository, which `app/build.gradle.kts` adds as a test
resource folder.

`ContractFixturesTest` fails when one of the nine files is missing, when a new file has no check, or
when the app reads a file differently from how the server writes it. What the app has beyond the
contract is listed at the top of that test.
