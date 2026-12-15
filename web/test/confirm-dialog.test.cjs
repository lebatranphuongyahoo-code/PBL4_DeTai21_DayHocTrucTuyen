const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { loadSource } = require('./helpers/load.cjs');

// Minimal hook runtime: persistent state/ref slots, effects run after every render.
function mount() {
  const slots = [];
  let cursor = 0;
  let effects = [];
  const hooks = {
    ...React,
    useState(initial) {
      const i = cursor++;
      if (!(i in slots)) slots[i] = initial;
      return [slots[i], value => { slots[i] = typeof value === 'function' ? value(slots[i]) : value; }];
    },
    useRef(initial) {
      const i = cursor++;
      return slots[i] ?? (slots[i] = { current: initial });
    },
    useEffect(effect) {
      effects.push(effect);
    },
  };
  const { ConfirmHost, useConfirm } = loadSource('ConfirmDialog', { react: hooks });
  const calls = { showModal: 0, focused: 0 };
  let tree;
  function render() {
    cursor = 0;
    effects = [];
    tree = ConfirmHost();
    // The real DOM would attach these refs while mounting the <dialog> and its buttons.
    slots[1].current = tree ? { showModal() { calls.showModal++; } } : null;
    slots[2].current = { focus() { calls.focused++; } };
    for (const effect of effects) effect();
  }
  function find(node, predicate) {
    if (Array.isArray(node)) return node.map(x => find(x, predicate)).find(Boolean);
    if (!node || typeof node !== 'object') return undefined;
    return predicate(node) ? node : find(node.props?.children, predicate);
  }
  function text(node) {
    if (Array.isArray(node)) return node.map(text).join('');
    if (node == null || typeof node === 'boolean') return '';
    return typeof node === 'object' ? text(node.props?.children) : String(node);
  }
  const button = label => find(tree, n => n.type === 'button' && text(n) === label);
  render();
  return { confirm: useConfirm(), render, tree: () => tree, button, text, calls };
}

const options = {
  title: 'Xóa thành viên',
  message: 'Xóa An khỏi lớp?',
  confirmLabel: 'Xóa khỏi lớp',
  danger: true,
};

test('confirm resolves true when the confirm button is pressed', async () => {
  const h = mount();
  assert.equal(h.tree(), null, 'nothing is shown before a question is asked');
  const answer = h.confirm(options);
  h.render();
  assert.equal(h.tree().type, 'dialog');
  assert.match(h.text(h.tree()), /Xóa thành viên/);
  assert.match(h.text(h.tree()), /Xóa An khỏi lớp\?/);
  assert.equal(h.calls.showModal, 1, 'opened as a modal dialog');
  assert.equal(h.calls.focused, 1, 'the safe (cancel) button gets the focus');
  h.button('Xóa khỏi lớp').props.onClick();
  assert.equal(await answer, true);
  h.render();
  assert.equal(h.tree(), null, 'dialog is removed after answering');
});

test('confirm resolves false when cancelled with the button', async () => {
  const h = mount();
  const answer = h.confirm(options);
  h.render();
  h.button('Hủy').props.onClick();
  assert.equal(await answer, false);
});

test('Escape (native cancel event) resolves false and keeps the dialog from closing itself', async () => {
  const h = mount();
  const answer = h.confirm(options);
  h.render();
  let prevented = false;
  h.tree().props.onCancel({ preventDefault() { prevented = true; } });
  assert.equal(prevented, true);
  assert.equal(await answer, false);
});

test('without a mounted host the action is cancelled instead of confirmed', async () => {
  const { useConfirm } = loadSource('ConfirmDialog', { react: { ...React } });
  const warn = console.warn;
  console.warn = () => {};
  try {
    assert.equal(await useConfirm()(options), false);
  } finally {
    console.warn = warn;
  }
});

test('infoOnly renders only the close button and resolves false', async () => {
  const h = mount();
  const answer = h.confirm({ title: 'Thông báo', message: 'Đang làm chủ lớp.', cancelLabel: 'Đã hiểu', infoOnly: true });
  h.render();
  assert.equal(h.button('Đồng ý'), undefined);
  h.button('Đã hiểu').props.onClick();
  assert.equal(await answer, false);
});
