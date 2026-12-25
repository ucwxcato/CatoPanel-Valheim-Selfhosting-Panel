import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { toProblem } from "../api/client";
import { Button } from "./Button";
import { ServerStateMark } from "./ServerStateMark";
import { TextField } from "./TextField";
import { SERVER_STATES } from "./states";

describe("Button", () => {
  it("explains why it is unavailable and does nothing", async () => {
    const onClick = vi.fn();
    render(<Button onClick={onClick} type="submit" unavailable="You need permission to stop this server.">Stop server</Button>);
    const button = screen.getByRole("button", { name: "Stop server" });
    expect(button).toHaveAccessibleDescription("You need permission to stop this server.");
    expect(button).toHaveAttribute("type", "button");
    await userEvent.tab();
    expect(button).toHaveFocus();
    await userEvent.click(button);
    await userEvent.keyboard("{Enter}");
    expect(onClick).not.toHaveBeenCalled();
  });

  it("does not submit a form unless asked", () => {
    render(<Button>Show</Button>);
    expect(screen.getByRole("button")).toHaveAttribute("type", "button");
  });
});

it("a field announces its hint and error", () => {
  render(<TextField label="Port" hint="UDP" error="Already used." />);
  const input = screen.getByLabelText("Port");
  expect(input).toBeInvalid();
  expect(input).toHaveAccessibleDescription("UDP Already used.");
});

it("every server state has its own word", () => {
  const words = Object.values(SERVER_STATES).map((state) => state.word);
  expect(new Set(words).size).toBe(words.length);
  render(<ServerStateMark state="CRASHED" />);
  expect(screen.getByText("Crashed")).toBeInTheDocument();
});

it("shows a problem from the panel, and a plain message for anything else", () => {
  const problem = { type: "about:blank", title: "No.", status: 403, code: "FORBIDDEN", requestId: "r" };
  expect(toProblem(problem)).toBe(problem);
  for (const other of [undefined, "<html>502</html>", new TypeError("Failed to fetch")]) expect(toProblem(other).code).toBe("NO_ANSWER");
});
