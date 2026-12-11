"""Write the GraphQL SDL to server/schema.graphql: `python -m riri.export_schema`."""

import sys
from pathlib import Path

from strawberry.printer import print_schema

from riri.api.schema import schema

DEFAULT_PATH = Path(__file__).resolve().parents[2] / "schema.graphql"


def main() -> None:
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_PATH
    target.write_text(print_schema(schema) + "\n", encoding="utf-8")
    print(f"wrote {target}")


if __name__ == "__main__":
    main()
