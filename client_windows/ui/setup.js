/** The window of the installer: the same exe shows it when it is started outside of the folder of the app. First the place,
 *  then the sign-ins, which are the whole setup. */
import { banner } from './banner.js';
import { h, icon } from './dom.js';
import { setLook } from './look.js';
import { checkAccounts, complain, invoke, on, SERVICES, signIn, state } from './store.js';

const [place, go, pick, folder, shortcut, trouble, accounts, logins, done] =
  ['place', 'go', 'pick', 'folder', 'shortcut', 'trouble', 'accounts', 'logins', 'done'].map((id) => document.getElementById(id));
const show = (path) => { folder.textContent = path; };

setLook({});
banner(document.querySelector('canvas'), 'vk');
document.getElementById('close').onclick = () => window.__TAURI__.window.getCurrentWindow().close();
addEventListener('contextmenu', (event) => event.preventDefault());

pick.onclick = async () => {
  const picked = await invoke('pick_folder', { title: 'Папка для MusicHub' });
  // The files get a folder of their own, not a place among the others.
  if (picked) show(/[\\/]MusicHub$/i.test(picked) ? picked : `${picked.replace(/[\\/]$/, '')}\\MusicHub`);
};
go.onclick = async () => {
  for (const control of [go, pick, shortcut]) control.disabled = true;
  go.classList.add('wait');
  trouble.textContent = '';
  try {
    await invoke('install', { folder: folder.textContent, shortcut: shortcut.checked, agent: navigator.userAgent });
    place.hidden = true;
    accounts.hidden = false;
    // After an installation over the app its sign-ins are still there.
    checkAccounts(Object.keys(SERVICES));
  } catch (error) {
    trouble.textContent = error.message;
    for (const control of [go, pick, shortcut]) control.disabled = false;
    go.classList.remove('wait');
  }
};

/** One service: its mark and under it the button, or who is signed in. */
const login = (service) => {
  const account = state.accounts[service];
  const enter = async (event) => {
    event.target.disabled = true;
    await signIn(service);
    draw();
  };
  return h('section.group', icon(service), h('b', SERVICES[service].full),
    account ? h('div.in', { title: account }, icon('check'), h('span', account.replace(' · ', '\n'))) : h('button.main', { type: 'button', onclick: enter }, 'Войти'));
};
function draw() {
  const signed = Object.values(state.accounts).some(Boolean);
  logins.replaceChildren(...Object.keys(SERVICES).map(login));
  done.textContent = signed ? 'Готово' : 'Пропустить';
  done.className = signed ? 'main' : 'quiet';
}
on('accounts', draw);
draw();
done.onclick = () => {
  done.disabled = true;
  // The app starts by itself, and this window closes.
  invoke('finish', { folder: folder.textContent }).catch((error) => { done.disabled = false; complain(error); });
};

const plan = await invoke('plan');
show(plan.folder);
pick.textContent = `Изменить путь установки (требуется ${Math.ceil(plan.size / 2 ** 20)} МБ)`;
