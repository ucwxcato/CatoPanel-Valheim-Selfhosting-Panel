import { defaultKeymap, history, historyKeymap } from "@codemirror/commands";
import { HighlightStyle, StreamLanguage, syntaxHighlighting, type StreamParser } from "@codemirror/language";
import { json } from "@codemirror/legacy-modes/mode/javascript";
import { properties } from "@codemirror/legacy-modes/mode/properties";
import { toml } from "@codemirror/legacy-modes/mode/toml";
import { xml } from "@codemirror/legacy-modes/mode/xml";
import { yaml } from "@codemirror/legacy-modes/mode/yaml";
import { highlightSelectionMatches, search, searchKeymap } from "@codemirror/search";
import { Annotation, EditorState } from "@codemirror/state";
import { drawSelection, EditorView, highlightActiveLine, keymap, lineNumbers } from "@codemirror/view";
import { tags } from "@lezer/highlight";
import { useEffect, useRef } from "react";
import { flushSync } from "react-dom";

const LANGUAGES: Record<string, StreamParser<unknown>> = { json, yaml, yml: yaml, toml, xml, cfg: properties, ini: properties };

const colours = HighlightStyle.define([
  { tag: [tags.comment, tags.meta], color: "var(--color-text-muted)" },
  { tag: [tags.heading, tags.keyword, tags.tagName], color: "var(--color-accent-mead)" },
  { tag: [tags.propertyName, tags.attributeName, tags.definition(tags.variableName)], color: "var(--color-info-frost)" },
  { tag: [tags.string, tags.quote], color: "var(--color-ok-moss)" },
  { tag: [tags.number, tags.bool, tags.atom], color: "var(--color-ok-moss)" },
]);

const theme = EditorView.theme({
  "&": { height: "100%", color: "var(--color-text)", backgroundColor: "var(--color-bg-console)" },
  "&.cm-focused": { outline: "none" },
  ".cm-scroller": { fontFamily: "var(--font-mono)", fontSize: "14px", lineHeight: "1.6" },
  ".cm-content": { caretColor: "var(--color-text)" },
  ".cm-cursor": { borderLeftColor: "var(--color-text)" },
  ".cm-gutters": { backgroundColor: "var(--color-bg-console)", color: "var(--color-text-muted)", border: "none" },
  ".cm-activeLine": { backgroundColor: "rgb(255 232 200 / 0.05)" },
  "&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground, .cm-selectionBackground": { backgroundColor: "var(--color-bg-raised)" },
  ".cm-searchMatch, .cm-selectionMatch": { backgroundColor: "rgb(255 232 200 / 0.2)" },
  ".cm-panels": { backgroundColor: "var(--color-bg-raised)", color: "var(--color-text)", border: "none" },
  ".cm-panels input, .cm-panels button": { font: "inherit", color: "inherit", background: "var(--color-bg-console)", border: "1px solid var(--color-border-control)", borderRadius: "4px", padding: "4px 8px" },
}, { dark: true });

const fromOutside = Annotation.define<boolean>();

interface EditorProps {
  label: string;
  /** Where the text came from. Another key gives a new editor with its own undo steps. */
  name: string;
  text: string;
  readOnly: boolean;
  onChange: (text: string) => void;
  onSave: () => void;
}

/**
 * The editor lives in a shadow root. Only there it uses style sheets that the panel's security headers allow;
 * in the page itself it would add <style> elements, which they block.
 */
export default function Editor({ label, name, text, readOnly, onChange, onSave }: EditorProps) {
  const host = useRef<HTMLDivElement>(null);
  const view = useRef<EditorView | null>(null);
  const latest = useRef({ onChange, onSave });
  const first = useRef(text);
  useEffect(() => {
    latest.current = { onChange, onSave };
    first.current = text;
  });

  useEffect(() => {
    const element = host.current;
    if (!element) return;
    const root = element.shadowRoot ?? element.attachShadow({ mode: "open" });
    const crlf = first.current.includes("\r\n");
    const parser = LANGUAGES[name.slice(name.lastIndexOf(".") + 1).toLowerCase()];
    const editor = new EditorView({
      parent: root,
      root,
      state: EditorState.create({
        doc: first.current,
        extensions: [
          lineNumbers(), history(), drawSelection(), highlightActiveLine(), highlightSelectionMatches(), search({ top: true }),
          // Tab keeps moving the focus, so that nobody is caught in here without a mouse.
          keymap.of([{ key: "Mod-s", preventDefault: true, run: () => { latest.current.onSave(); return true; } }, ...searchKeymap, ...historyKeymap, ...defaultKeymap]),
          EditorState.readOnly.of(readOnly),
          EditorView.contentAttributes.of({ "aria-label": label, spellcheck: "false" }),
          ...(parser ? [StreamLanguage.define(parser)] : []),
          syntaxHighlighting(colours), theme,
          EditorView.updateListener.of((update) => {
            if (!update.docChanged || update.transactions.some((it) => it.annotation(fromOutside))) return;
            const lines = update.state.doc.toString();
            // At once, or Ctrl+S straight after a key would save what was there before it.
            flushSync(() => latest.current.onChange(crlf ? lines.replaceAll("\n", "\r\n") : lines));
          }),
        ],
      }),
    });
    view.current = editor;
    return () => {
      editor.destroy();
      view.current = null;
    };
  }, [label, name, readOnly]);

  // The text was replaced from outside: another version, or what is on the server now.
  useEffect(() => {
    const editor = view.current;
    const wanted = text.replaceAll("\r\n", "\n");
    if (editor && editor.state.doc.toString() !== wanted) editor.dispatch({ changes: { from: 0, to: editor.state.doc.length, insert: wanted }, annotations: fromOutside.of(true) });
  }, [text]);

  return <div ref={host} className="editor" />;
}
