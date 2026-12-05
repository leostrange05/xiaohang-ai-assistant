from enum import StrEnum
from typing import Annotated, Literal

from pydantic import (
    BaseModel,
    ConfigDict,
    Field,
    StringConstraints,
    field_validator,
    model_validator,
)

ShortText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]
VerbatimText = Annotated[str, StringConstraints(strip_whitespace=False)]


class Role(StrEnum):
    ANALYST = "analyst"
    GENERATOR = "generator"
    REVIEWER = "reviewer"
    REVISER = "reviser"
    DEBUGGER = "debugger"


class RequestModel(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class GenerateRequest(RequestModel):
    role: Role
    language: str = Field(min_length=1, max_length=40)
    instruction: str = Field(min_length=1, max_length=8000)
    context: VerbatimText = Field(default="", max_length=24000)
    constraints: list[ShortText] = Field(default_factory=list, max_length=20)
    max_tokens: int = Field(default=1024, ge=64, le=8192)
    temperature: float = Field(default=0.2, ge=0, le=1)


class DebugRequest(RequestModel):
    language: str = Field(min_length=1, max_length=40)
    code: VerbatimText = Field(min_length=1, max_length=24000)
    error_message: VerbatimText = Field(default="", max_length=12000)
    test_output: VerbatimText = Field(default="", max_length=12000)
    requirements: str = Field(default="", max_length=8000)
    constraints: list[ShortText] = Field(default_factory=list, max_length=20)
    max_tokens: int = Field(default=1024, ge=64, le=8192)
    temperature: float = Field(default=0.2, ge=0, le=1)

    @field_validator("code")
    @classmethod
    def require_code(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("需要提供非空代码")
        # Leading whitespace can be the cause of a Python error; preserve the evidence.
        return value

    @model_validator(mode="after")
    def require_failure_evidence(self):
        if not self.error_message.strip() and not self.test_output.strip():
            raise ValueError("需要提供报错信息或实际测试结果")
        return self


class TokenUsage(BaseModel):
    prompt_tokens: int = Field(ge=0)
    completion_tokens: int = Field(ge=0)
    total_tokens: int = Field(ge=0)


class DebugFeedback(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    diagnosis: str = Field(min_length=1, max_length=16000)
    evidence: list[ShortText] = Field(min_length=1, max_length=20)
    suggestions: list[ShortText] = Field(min_length=1, max_length=20)
    verification_steps: list[ShortText] = Field(min_length=1, max_length=20)
    suggested_code: VerbatimText | None = Field(default=None, max_length=32000)


class GenerateResponse(BaseModel):
    success: Literal[True] = True
    request_id: str
    role: Role
    source: Literal["mock", "model"]
    model: str
    content: str
    finish_reason: Literal["completed"] = "completed"
    usage: TokenUsage | None = None
    code_executed: Literal[False] = False


class DebugResponse(GenerateResponse):
    feedback: DebugFeedback


class ErrorDetail(BaseModel):
    code: str
    message: str
    retryable: bool


class ErrorResponse(BaseModel):
    success: Literal[False] = False
    request_id: str
    error: ErrorDetail
