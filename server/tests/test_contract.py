from pathlib import Path

import graphql
from graphql import GraphQLSchema
from graphql.utilities import find_breaking_changes, find_dangerous_changes
from strawberry.printer import print_schema

from riri.api.schema import schema

ROOT = Path(__file__).resolve().parents[2]
CONTRACT = ROOT / "docs" / "specs" / "api.graphql"
EXPORTED = ROOT / "server" / "schema.graphql"


def contract_schema() -> GraphQLSchema:
    return graphql.build_schema(CONTRACT.read_text(encoding="utf-8"))


def server_schema() -> GraphQLSchema:
    return graphql.build_schema(print_schema(schema))


def describe(s: GraphQLSchema) -> dict[str, object]:
    """Structural fingerprint: type kinds, fields (type, args), enum values, input fields."""
    out: dict[str, object] = {}
    for name, t in s.type_map.items():
        if name.startswith("__"):
            continue
        if isinstance(t, graphql.GraphQLObjectType):
            out[name] = ("object", {f: (str(fd.type), {a: str(ad.type) for a, ad in
                                                       fd.args.items()})
                                    for f, fd in t.fields.items()})
        elif isinstance(t, graphql.GraphQLInputObjectType):
            out[name] = ("input", {f: str(fd.type) for f, fd in t.fields.items()})
        elif isinstance(t, graphql.GraphQLEnumType):
            out[name] = ("enum", sorted(t.values))
        else:
            out[name] = (type(t).__name__,)
    return out


def test_no_breaking_or_dangerous_changes_in_both_directions() -> None:
    contract, server = contract_schema(), server_schema()
    for old, new, label in ((contract, server, "contract -> server"),
                            (server, contract, "server -> contract")):
        breaking = [c.description for c in find_breaking_changes(old, new)]
        dangerous = [c.description for c in find_dangerous_changes(old, new)]
        assert not breaking, f"{label} breaking: {breaking}"
        assert not dangerous, f"{label} dangerous: {dangerous}"


def test_type_and_field_names_match() -> None:
    contract, server = describe(contract_schema()), describe(server_schema())
    assert set(contract) == set(server)
    for name in contract:
        assert contract[name] == server[name], name


def test_exported_schema_file_is_current() -> None:
    assert EXPORTED.read_text(encoding="utf-8").strip() == print_schema(schema).strip(), (
        "server/schema.graphql is stale: run `uv run python -m riri.export_schema`")
