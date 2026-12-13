/**
 * Small DOM helpers shared by the drawer panels built in script (ship-controls.js, area-survey.js).
 */

let nextId = 0;

/** A document-unique element ID starting with `prefix`. */
export function uniqueId(prefix) {
  return prefix + "-" + ++nextId;
}

/** Creates an element: `text`, `className`, `dataset`, `on<event>` and plain attributes. */
export function h(tag, properties = {}, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(properties)) {
    if (value == null || value === false) continue;
    if (name === "text") element.textContent = value;
    else if (name === "className") element.className = value;
    else if (name === "dataset") Object.assign(element.dataset, value);
    else if (name.startsWith("on")) element.addEventListener(name.slice(2), value);
    else element.setAttribute(name, value === true ? "" : String(value));
  }
  element.append(...children.flat().filter(child => child != null && child !== false));
  return element;
}

/** Sets an element's text only when it changes, so screen readers and selections are not disturbed. */
export function setText(element, value) {
  if (element.textContent !== value) element.textContent = value;
}

export function setHidden(element, hidden) {
  if (element.hidden !== hidden) element.hidden = hidden;
}
