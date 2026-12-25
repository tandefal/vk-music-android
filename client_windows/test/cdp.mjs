/** The few steps of the Chrome DevTools protocol the checks need. It drives a browser, or the app itself when it is started
 *  with WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS="--remote-debugging-port=9555 --mute-audio". */
export async function connect(port, match = () => true) {
  let target;
  for (let tries = 0; tries < 100 && !target; tries++) {
    const all = await fetch(`http://127.0.0.1:${port}/json`).then((answer) => answer.json(), () => []);
    target = all.find((page) => page.type === 'page' && match(page));
    if (!target) await wait(200);
  }
  if (!target) throw new Error('no page to drive');
  const socket = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  const answers = new Map();
  /** What went wrong in the page by itself. */
  const log = [];
  socket.onmessage = ({ data }) => {
    const { id, result, error, method, params } = JSON.parse(data);
    if (id) error ? answers.get(id)[1](new Error(error.message)) : answers.get(id)[0](result);
    else if (method === 'Runtime.exceptionThrown') log.push(params.exceptionDetails.exception?.description ?? params.exceptionDetails.text);
    else if (method === 'Runtime.consoleAPICalled' && params.type === 'error') log.push(params.args.map((part) => part.value ?? part.description).join(' '));
  };
  let last = 0;
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    answers.set(++last, [resolve, reject]);
    socket.send(JSON.stringify({ id: last, method, params }));
  });
  await send('Runtime.enable');
  await send('Page.enable');

  const run = async (expression) => {
    const { result, exceptionDetails } = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true, userGesture: true });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  };
  const until = async (expression, ms = 8000) => {
    for (const end = Date.now() + ms; Date.now() < end; await wait(60)) if (await run(expression)) return true;
    throw new Error(`waited in vain for ${expression}`);
  };
  /** `what` is a selector, optionally with the words the element has to contain. */
  const click = async (what, words = '', button = 'left') => {
    const place = await run(`(() => {
      const found = [...document.querySelectorAll(${JSON.stringify(what)})].find((node) => node.textContent.includes(${JSON.stringify(words)}));
      found?.scrollIntoView({ block: 'nearest' });
      const box = found?.getBoundingClientRect();
      return box && { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    })()`);
    if (!place) throw new Error(`nothing to click at ${what} ${words}`);
    await send('Input.dispatchMouseEvent', { type: 'mouseMoved', ...place });
    for (const type of ['mousePressed', 'mouseReleased']) await send('Input.dispatchMouseEvent', { type, ...place, button, clickCount: 1 });
    await wait(60);
  };
  const key = async (key, keyCode, modifiers = 0) => {
    const text = key === 'Enter' ? '\r' : undefined;
    for (const type of ['keyDown', 'keyUp']) await send('Input.dispatchKeyEvent', { type, key, windowsVirtualKeyCode: keyCode, modifiers, ...(type === 'keyDown' && { text }) });
    await wait(60);
  };
  const type = (text) => send('Input.insertText', { text });
  const picture = async () => Buffer.from((await send('Page.captureScreenshot')).data, 'base64');
  return { send, log, run, until, click, key, type, picture };
}

export const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
