/**
 * Small DOM helpers for the Navigation drawer's panels (airfields-panel.js, procedure-editor.js):
 * select options rebuilt only when they change, keyed list rows that keep their focus as lists
 * refresh, and number fields that treat an empty input as no value.
 */

/** Replaces a select's options only when `entries` (`[value, label]` pairs) change, then selects `selected`. */
export function setOptions(select, entries, placeholder, selected) {
  const signature = JSON.stringify([placeholder, entries]);
  if (select.dataset.options !== signature) {
    const options = entries.map(([value, label]) => new Option(label, value));
    if (placeholder) options.unshift(new Option(placeholder, ""));
    select.replaceChildren(...options);
    select.dataset.options = signature;
  }
  if (select.value !== selected) select.value = selected;
}

/** An input's number, or null when it is empty. */
export function readNumber(input) {
  return !input || input.value === "" ? null : input.valueAsNumber;
}

/** Shows `value` in a number input, or leaves it empty. */
export function writeNumber(input, value) {
  if (input) input.value = Number.isFinite(value) ? String(value) : "";
}

/** Sets an element's text only when it differs, so screen readers and selection aren't disturbed. */
export function setText(element, text) {
  if (element.textContent !== text) element.textContent = text;
}

/** A list row's button: a leading mark, a name and a short description. */
export function rowButton(iconClass, onClick) {
  const button = document.createElement("button");
  button.type = "button";
  const icon = document.createElement("span");
  icon.className = iconClass;
  icon.setAttribute("aria-hidden", "true");
  button.append(icon, document.createElement("b"), document.createElement("small"));
  button.addEventListener("click", onClick);
  return button;
}

/** Updates a row button from rowButton(): its name, description, pressed state and leading text. */
export function writeRow(button, { name, description, pressed, leading = null, title = "" }) {
  const [icon, label, detail] = button.children;
  if (leading !== null) setText(icon, leading);
  if (label.textContent !== name) label.textContent = label.title = name;
  setText(detail, description);
  detail.title = title;
  button.setAttribute("aria-pressed", String(pressed));
}

/**
 * Keeps `list`'s rows in the order of `items`, reusing each item's row by `key(item)` in `rows`
 * (a Map). `create(item)` returns a new row's button and `update(button, item)` refreshes it.
 */
export function syncRows(list, rows, items, { key, create, update }) {
  const keys = new Set(items.map(key));
  for (const [id, row] of rows) {
    if (keys.has(id)) continue;
    row.remove();
    rows.delete(id);
  }
  for (const [index, item] of items.entries()) {
    const id = key(item);
    let row = rows.get(id);
    if (!row) {
      row = document.createElement("li");
      row.append(create(item));
      rows.set(id, row);
    }
    update(row.firstElementChild, item);
    if (list.children[index] !== row) list.insertBefore(row, list.children[index] ?? null);
  }
}
