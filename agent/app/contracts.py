"""Contratos cerrados por región. La identidad de activos se decide fuera del LLM."""
import json
from typing import Generic, Literal, TypeVar

from pydantic import BaseModel, ConfigDict, Field, field_validator


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Reading(Strict):
    raw_value: str
    sources: list[int]
    bbox: list[float]

    @field_validator("bbox")
    @classmethod
    def valid_box(cls, value):
        if len(value) != 4 or not (0 <= value[0] < value[2] <= 1 and 0 <= value[1] < value[3] <= 1):
            raise ValueError("Caja inválida")
        return value


class ReviewedReading(Reading):
    # El texto libre nunca decide si un registro entra al conteo.
    observation: str | None
    uncertainty: Literal["illegible", "ambiguous_value", "ambiguous_symbol"] | None
    blocking_reason: Literal["conflict", "missing_data", "invalid_source"] | None


class Valve(ReviewedReading):
    block: Literal["valve_list"]
    ifc_class: Literal["IfcValve"]
    tag: str | None
    quantity: int | None
    service: str | None
    operation: str | None
    line: str | None
    function: str | None


class Symbol(ReviewedReading):
    block: Literal["tags"]
    ifc_class: Literal["IfcValve"]
    tag: str | None
    symbol: Literal["visible", "uncertain", "note", "fragment"]


class Legend(ReviewedReading):
    block: Literal["legend"]
    code: str
    description: str
    category: Literal["valve", "service", "instrument", "other"]
    mechanism: Literal["BALL", "NEEDLE", "BUTTERFLY", "GLOBE", "OTHER", "UNKNOWN"]
    actuation: Literal["FLOAT", "SOLENOID", "PNEUMATIC", "MOTORIZED", "UNKNOWN"]
    predefined_type: Literal["CHECK", "ISOLATING", "PRESSURERELIEF", "NOTDEFINED"]


class Header(ReviewedReading):
    block: Literal["title", "revisions"]
    drawing_number: str | None
    revision: str | None
    sheet: str | None
    description: str | None
    project: str | None
    client: str | None
    date: str | None
    prepared_by: str | None
    reviewed_by: str | None
    approved_by: str | None


class Cell(Strict):
    name: str
    value: str


class Other(ReviewedReading):
    block: Literal["references", "notes", "line_list", "tie_ins", "steel", "steel_summary",
                   "plates", "accessories", "others", "supports", "equipment_header", "other"]
    cells: list[Cell]


T = TypeVar("T", bound=Reading)


class Extraction(Strict, Generic[T]):
    rows: list[T]

    @field_validator("rows", mode="before")
    @classmethod
    def decode_once(cls, value):
        return json.loads(value) if isinstance(value, str) else value


class Row(BaseModel):
    """Adaptador interno para lectores anteriores y la API documental."""
    block: str
    raw_value: str
    fields: dict[str, str]
    sources: list[int] = Field(default_factory=list)
    bbox: tuple[float, float, float, float]


def adapt(item):
    fields = item.model_dump(exclude={"raw_value", "bbox", "sources", "block"}, exclude_none=True)
    if isinstance(item, Other):
        fields.pop("cells")
        protected = {"uncertainty", "observation", "blocking_reason"}
        fields.update({cell.name: cell.value for cell in item.cells if cell.name not in protected})
    return Row(block=item.block, raw_value=item.raw_value, sources=item.sources,
               bbox=item.bbox, fields={k: str(v) for k, v in fields.items()})


def schema_for(stage):
    return Extraction[{"title": Header, "valves": Valve, "graphics": Symbol,
                       "legend": Legend}.get(stage, Other)]
