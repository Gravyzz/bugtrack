const app = document.querySelector('#app');
const labels = {
  role: {MANAGER:'руководитель',TESTER:'тестировщик',DEVELOPER:'разработчик',OBSERVER:'наблюдатель'},
  status: {NEW:'Новый',OPEN:'Открыт',IN_PROGRESS:'В работе',IN_REVIEW:'На проверке',RETURNED:'Возвращён',CLOSED:'Закрыт',REJECTED:'Отклонён'},
  severity: {BLOCKER:'Блокирующий',CRITICAL:'Критический',MAJOR:'Значительный',MINOR:'Незначительный'},
  priority: {URGENT:'Срочный',HIGH:'Высокий',NORMAL:'Обычный',LOW:'Низкий'}
};
let user = null;
let selectedProject = null;
let renderVersion = 0;
const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const date = value => new Intl.DateTimeFormat('ru-RU',{dateStyle:'short',timeStyle:'short',timeZone:'Europe/Moscow'}).format(new Date(value));
const options = (map, selected='', all=false) => (all?'<option value="">Все</option>':'') + Object.entries(map).map(([key,label])=>`<option value="${esc(key)}" ${key===selected?'selected':''}>${esc(label)}</option>`).join('');
const planDate = value => value ? value.split('-').reverse().join('.') : 'Не задан';

class ApiError extends Error {
  constructor(status, data) { super(data.message || 'Не удалось выполнить действие.'); this.status=status; this.fields=data.fields || {}; }
}

async function api(path, {method='GET', body}={}) {
  let response;
  try {
    response = await fetch('/api'+path, {method, credentials:'same-origin', headers:{
        ...(body !== undefined ? {'Content-Type':'application/json'} : {}),
        ...(user && method !== 'GET' ? {'X-CSRF-Token':user.csrfToken} : {})
      }, ...(body !== undefined ? {body:JSON.stringify(body)} : {})});
  } catch {
    throw new ApiError(0,{message:method==='POST' && path.includes('/bugs')
          ? 'Связь потеряна. Баг мог сохраниться. Проверьте список перед повторной отправкой.'
          : 'Не удалось связаться с сервером. Проверьте подключение и повторите действие.'});
  }
  const data = response.status === 204 ? null : await response.json();
  if (!response.ok) throw new ApiError(response.status,data);
  return data;
}


function shell(content, screen='', current='') {
  app.setAttribute('aria-busy','false');
  app.innerHTML=`<div class="shell"><header class="header"><a class="brand" href="#projects">BugTrack</a>
    ${user?`<nav class="nav" aria-label="Основная навигация"><a href="#projects" ${current==='projects'?'aria-current="page"':''}>Мои проекты</a>${selectedProject?`<a href="#project/${selectedProject.id}" ${current==='bugs'?'aria-current="page"':''}>Баги</a>`:''}${selectedProject?.myRoles.includes('MANAGER')?`<a href="#project/${selectedProject.id}/settings" ${current==='settings'?'aria-current="page"':''}>Настройки</a>`:''}</nav><div class="account"><span>${esc(user.name)}</span><button type="button" class="logout" id="logout">Выйти</button></div>`:''}
    </header><main id="content" class="content" data-screen="${screen}" tabindex="-1">${content}</main></div>`;
  document.querySelector('#logout')?.addEventListener('click', async event=>{
    if (document.querySelector('#bug-form') && !confirm('Выйти? Черновик формы останется в этом браузере.')) return;
    event.target.disabled=true;
    try { await api('/auth/logout',{method:'POST'}); user=null; selectedProject=null; location.hash='login'; render(); }
    catch(error) { if(error.status===401){user=null;render();}else{showPageError(error.message);event.target.disabled=false;} }
  });
  document.querySelector('h1')?.setAttribute('tabindex','-1');
  document.querySelector('h1')?.focus({preventScroll:true});
  document.querySelector('form')?.addEventListener('input', event=>{
    const input=event.target;
    if(input.hasAttribute('aria-invalid')) {
      input.removeAttribute('aria-invalid');
      const error=document.getElementById(input.name+'-error');if(error)error.textContent='';
      if(!input.form.querySelector('[aria-invalid=true]')) {
        const message=input.form.querySelector('[role=alert]');if(message)message.textContent='';
      }
    }
  });
}

function showPageError(message) {
  let box=document.querySelector('#page-error');
  if(!box){box=document.createElement('p');box.id='page-error';box.className='message';box.setAttribute('role','alert');document.querySelector('main').prepend(box);}
  box.textContent=message;
}

function field(name,label,{type='text',value='',max=200,required=false,rows=false,items=null}={}) {
  const attr=`id="${name}" name="${name}" aria-describedby="${name}-error" ${required?'required':''}`;
  const control=items?`<select ${attr}>${options(items,value)}</select>`:rows
      ?`<textarea ${attr} maxlength="${max}" class="${name==='steps'?'steps':''}">${esc(value)}</textarea>`
      :`<input ${attr} type="${type}" maxlength="${max}" value="${esc(value)}" ${name==='password'?'autocomplete="current-password"':name==='email'?'autocomplete="username"':''}>`;
  return `<div class="field"><label for="${name}">${label}${required?' *':''}</label>${control}<p class="field-error" id="${name}-error"></p></div>`;
}

function formErrors(error, form) {
  form.querySelectorAll('.field-error').forEach(el=>el.textContent='');
  form.querySelectorAll('[aria-invalid]').forEach(el=>el.removeAttribute('aria-invalid'));
  for(const [name,message] of Object.entries(error.fields)) {
    const input=form.elements.namedItem(name);
    const target=document.getElementById(name+'-error');
    if(input && target){input.setAttribute('aria-invalid','true');target.textContent=message;}
  }
  const box=form.querySelector('[role=alert]'); box.textContent=error.message;
  (form.querySelector('[aria-invalid=true]') || box).focus();
}

function login(message='') {
  document.title='Вход | BugTrack';
  shell(`<h1>Вход</h1><form id="login-form" class="form" novalidate>
    ${field('email','Email',{type:'email',max:254})}${field('password','Пароль',{type:'password',max:128})}

    <p class="message" role="alert" tabindex="-1">${esc(message)}</p><div class="actions"><button class="btn" type="submit">Войти</button></div></form>`,'S01');
  document.querySelector('#login-form').addEventListener('submit',async event=>{
    event.preventDefault();const form=event.currentTarget,button=form.querySelector('button');button.disabled=true;button.textContent='Вход…';
    try {
      user=await api('/auth/login',{method:'POST',body:{email:form.email.value.trim(),password:form.password.value}});
      const target = location.hash && location.hash!=='#login' ? location.hash : '#projects';
      location.hash=target; await render();
    }catch(error){formErrors(error,form);button.disabled=false;button.textContent='Войти';}
  });
}

async function projects(version) {
  const data=await api('/projects'); if(version!==renderVersion)return;
  selectedProject=null;document.title='Мои проекты | BugTrack';
  shell(`<h1>Мои проекты</h1>${data.length?data.map(p=>`<section class="project" aria-label="${esc(p.name)}"><p>${esc(p.key)} - ${esc(p.name)}</p><p>Участники: ${p.members.map(m=>esc(m.name)+' - '+[...m.roles].sort().map(r=>labels.role[r]).join(', ')).join('; ')}.</p><div class="actions"><a class="btn" href="#project/${p.id}">Открыть ${esc(p.key)}</a></div></section>`).join(''):'<p class="empty">Вы пока не участвуете ни в одном проекте.</p>'}`,'S03','projects');
}

async function bugList(projectId, version) {
  const project=await api('/projects/'+projectId);if(version!==renderVersion)return;
  selectedProject=project;document.title=`Баги ${project.key} | BugTrack`;
  shell(`<h1>Баги проекта ${esc(project.key)}</h1><form id="filters" class="filters" role="search"><div class="field search"><label for="query">Поиск по номеру или заголовку</label><input id="query" name="query" maxlength="200" type="search"></div>
    <div class="field"><label for="status">Статус</label><select id="status" name="status">${options(labels.status,'',true)}</select></div>
    <div class="field"><label for="priority">Приоритет</label><select id="priority" name="priority">${options(labels.priority,'',true)}</select></div>
    <div class="actions"><button class="btn secondary" type="submit">Найти</button><button class="btn secondary" type="reset">Сбросить</button></div></form>
    <p id="list-status" role="status" aria-live="polite"></p><div class="table-wrap" id="bug-table"></div><div class="pagination" id="pagination"></div>
    ${project.canCreateBug?`<div class="actions"><a class="btn" href="#project/${project.id}/new">Новый баг</a></div>`:''}`,'S06','bugs');
  const filter=document.querySelector('#filters');let searchVersion=0;
  async function load(page=0){
    const n=++searchVersion;const status=document.querySelector('#list-status');status.textContent='Загрузка…';
    const params=new URLSearchParams(new FormData(filter));for(const [k,v] of [...params])if(!v)params.delete(k);params.set('page',page);
    try {
      const data=await api(`/projects/${projectId}/bugs?${params}`);if(version!==renderVersion||n!==searchVersion)return;
      status.textContent=`Найдено: ${data.total}`;
      document.querySelector('#bug-table').innerHTML=data.items.length?`<table><thead><tr><th>Номер</th><th>Заголовок</th><th>Статус</th><th>Приоритет</th><th>Исполнитель</th><th>Срок</th></tr></thead><tbody>${data.items.map(b=>`<tr><td><a href="#bug/${b.id}">${esc(b.code)}</a></td><td><a href="#bug/${b.id}">${esc(b.title)}</a></td><td>${labels.status[b.status]}</td><td>${labels.priority[b.priority]}</td><td>${esc(b.assignee || 'Не назначен')}</td><td>${planDate(b.deadline)}</td></tr>`).join('')}</tbody></table>`:'<p class="empty">Багов не найдено. Измените фильтры или создайте новый баг.</p>';
      const pagination=document.querySelector('#pagination');pagination.innerHTML=data.totalPages>1?`<button class="btn secondary" id="prev" ${page===0?'disabled':''}>Назад</button><span>Страница ${page+1} из ${data.totalPages}</span><button class="btn secondary" id="next" ${page+1>=data.totalPages?'disabled':''}>Далее</button>`:'';
      document.querySelector('#prev')?.addEventListener('click',()=>load(page-1));document.querySelector('#next')?.addEventListener('click',()=>load(page+1));
    }catch(error){if(version===renderVersion&&n===searchVersion){status.textContent='';handleError(error);}}
  }
  filter.addEventListener('submit',event=>{event.preventDefault();load();});
  filter.addEventListener('reset',()=>setTimeout(()=>load(),0));
  filter.status.addEventListener('change',()=>load());filter.priority.addEventListener('change',()=>load());
  await load();
}

async function newBug(projectId,version) {
  const project=await api('/projects/'+projectId);if(version!==renderVersion)return;
  if(!project.canCreateBug)throw new ApiError(403,{message:'Для создания бага недостаточно прав.'});
  selectedProject=project;document.title='Новый баг | BugTrack';
  const draftKey=`bugtrack.draft.${user.id}.${projectId}`;
  let draft={};try{draft=JSON.parse(sessionStorage.getItem(draftKey)||'{}');}catch{}
  shell(`<h1>Новый баг</h1><form id="bug-form" class="form" novalidate>
    ${field('title','Заголовок',{value:draft.title,required:true,max:200})}
    ${field('description','Описание',{value:draft.description,required:true,rows:true,max:10000})}
    ${field('steps','Шаги воспроизведения',{value:draft.steps,required:true,rows:true,max:10000})}
    ${field('expected','Ожидаемый результат',{value:draft.expected,required:true,max:5000})}
    ${field('actual','Фактический результат',{value:draft.actual,required:true,max:5000})}
    ${field('environment','Окружение',{value:draft.environment,max:2000})}
    ${field('severity','Серьёзность',{value:draft.severity||'MAJOR',required:true,items:labels.severity})}
    ${field('priority','Приоритет',{value:draft.priority||'NORMAL',required:true,items:labels.priority})}
    <p class="message" role="alert" tabindex="-1"></p><div class="actions"><button class="btn" type="submit">Создать</button><a class="btn secondary" id="cancel" href="#project/${projectId}">Отмена</a></div></form>`,'S07','bugs');
  const form=document.querySelector('#bug-form');
  const saveDraft=()=>{try{sessionStorage.setItem(draftKey,JSON.stringify(Object.fromEntries(new FormData(form))));}catch{}};
  form.addEventListener('input',saveDraft);form.addEventListener('change',saveDraft);
  document.querySelector('#cancel').addEventListener('click',event=>{
    if([...new FormData(form)].some(([k,v])=>!['severity','priority'].includes(k)&&v.trim())&&!confirm('Отменить создание и удалить черновик?')){event.preventDefault();return;}
    sessionStorage.removeItem(draftKey);
  });
  form.addEventListener('submit',async event=>{
    event.preventDefault();saveDraft();const button=form.querySelector('button[type=submit]');button.disabled=true;button.textContent='Сохранение…';
    try{const result=await api(`/projects/${projectId}/bugs`,{method:'POST',body:Object.fromEntries(new FormData(form))});sessionStorage.removeItem(draftKey);location.hash=`bug/${result.id}`;}
    catch(error){if(error.status===401){user=null;login('Сеанс завершён. Войдите снова, чтобы продолжить. Черновик сохранён.');}else{formErrors(error,form);document.querySelector('main').dataset.screen='S07E';button.disabled=false;button.textContent='Создать';}}
  });
}

function detail(label,value){return `<div><dt>${label}</dt><dd>${esc(value||'Не указан')}</dd></div>`;}

function canTakeBug(bug, project) {
  return project.myRoles.includes('DEVELOPER')
      && bug.status === 'OPEN'
      && (!bug.assigneeId || bug.assigneeId === project.myMemberId)
      && Boolean(bug.reviewerId)
      && bug.reviewerId !== project.myMemberId;
}

function canRefuseBug(bug, project) {
  return bug.status === 'IN_PROGRESS'
      && (
          project.myRoles.includes('MANAGER')
          || bug.assigneeId === project.myMemberId
      );
}

function canResumeBug(bug, project) {
  return project.myRoles.includes('DEVELOPER')
      && bug.status === 'RETURNED'
      && bug.assigneeId === project.myMemberId
      && Boolean(bug.reviewerId)
      && bug.reviewerId !== project.myMemberId;
}

function canSubmitFix(bug, project) {
  return project.myRoles.includes('DEVELOPER')
      && bug.status === 'IN_PROGRESS'
      && bug.assigneeId === project.myMemberId
      && Boolean(bug.reviewerId)
      && bug.reviewerId !== project.myMemberId;
}

function httpsLink(value) {
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && !url.username && !url.password;
  } catch {
    return false;
  }
}

function fixesSection(fixes, bug) {
  if (!fixes.length) return '';
  return `<section class="fixes" aria-label="Попытки исправления">
    <h2>Попытки исправления</h2>
    ${fixes.map((fix, index) => `<article class="fix-attempt">
      <h3>Попытка №${esc(fix.ordinal)}${index === 0 && bug.status === 'IN_REVIEW' ? ' — на проверке' : ''}</h3>
      <p>Релиз попытки: ${esc(fix.releaseVersion)}</p>
      <p>${esc(fix.author)} · ${date(fix.submittedAt)} (Москва)</p>
      <p class="fix-description">${esc(fix.description)}</p>
      <ul>${fix.links.map(link => `<li>${httpsLink(link)
        ? `<a href="${esc(link)}" target="_blank" rel="noopener noreferrer">${esc(link)}</a>`
        : esc(link)}</li>`).join('')}</ul>
      <p>${fix.accepted === true ? 'Принято' : fix.accepted === false ? 'Возвращено' : 'Решение не принято'}</p>
    </article>`).join('')}
  </section>`;
}

async function submitFix(bugId, version) {
  const bug = await api('/bugs/' + bugId);
  const project = await api('/projects/' + bug.projectId);
  if (version !== renderVersion) return;
  selectedProject = project;
  document.title = `Передача исправления ${bug.code} | BugTrack`;
  const key = `bugtrack.submit.${user.id}.${bug.id}`;
  let draft = {};
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) || '{}');
    if (saved && typeof saved === 'object') draft = saved;
  } catch {}
  const savedText = name => typeof draft[name] === 'string' ? draft[name] : '';
  const back = `<a class="btn secondary" href="#bug/${bug.id}">К карточке</a>`;
  const savedDraft = () => `<p>Сохранённый черновик:</p><pre class="saved-reason">${esc([
    savedText('releaseId'), savedText('description'), savedText('links')
  ].filter(Boolean).join('\n\n'))}</pre>`;

  if (!canSubmitFix(bug, project)) {
    shell(`<h1>Передача исправления ${esc(bug.code)}</h1>
      <p>Действие недоступно. Исправление отправляет текущий исполнитель из статуса «В работе».</p>
      ${Object.keys(draft).length ? savedDraft() : ''}${back}`, 'S12', 'bugs');
    return;
  }

  const releases = (await api('/projects/' + bug.projectId + '/releases'))
      .filter(release => !release.released);
  if (version !== renderVersion) return;
  if (!releases.length) {
    shell(`<h1>Передача исправления ${esc(bug.code)}</h1>
      <p>Нет невыпущенных релизов. Руководителю нужно добавить релиз.</p>
      ${Object.keys(draft).length ? savedDraft() : ''}${back}`, 'S12', 'bugs');
    return;
  }
  const releaseItems = {'': 'Выберите релиз'};
  releases.forEach(release => {
    releaseItems[release.id] = `${release.version}, ${planDate(release.plannedDate)}`;
  });
  const selectedRelease = savedText('releaseId');
  if (selectedRelease && !releaseItems[selectedRelease]) {
    releaseItems[selectedRelease] = 'Ранее выбранный релиз недоступен — выберите другой';
  }
  shell(`<h1>Передать исправление ${esc(bug.code)}</h1>
    <p>Укажите релиз исправления и ссылки на коммиты или MR. Плановый релиз бага не изменится.</p>
    <form id="submit-fix-form" class="form" novalidate>
      ${field('releaseId', 'Релиз исправления', {required: true, items: releaseItems, value: selectedRelease})}
      ${field('description', 'Описание исправления', {required: true, rows: true, max: 5000, value: savedText('description')})}
      ${field('links', 'HTTPS-ссылки на коммиты или MR', {required: true, rows: true, max: 40979, value: savedText('links')})}
      <p>Одна ссылка на строку. От 1 до 20 ссылок, каждая до 2048 символов.</p>
      <p class="message" role="alert" tabindex="-1"></p>
      <div class="actions">
        <button class="btn" type="submit">Передать на проверку</button>
        ${back}
        <button class="btn secondary" type="button" id="reload-submit" hidden>Загрузить актуальные данные</button>
      </div>
    </form>`, 'S12', 'bugs');

  const form = document.querySelector('#submit-fix-form');
  const button = form.querySelector('button[type=submit]');
  const reload = form.querySelector('#reload-submit');
  const values = () => Object.fromEntries(new FormData(form));
  const saveDraft = () => {
    try { sessionStorage.setItem(key, JSON.stringify(values())); } catch {}
  };
  form.addEventListener('input', saveDraft);
  form.addEventListener('change', saveDraft);
  reload.addEventListener('click', () => { saveDraft(); render(); });
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (button.disabled) return;
    saveDraft();
    const data = values();
    const description = data.description.trim();
    const links = data.links.split(/\r?\n/).map(link => link.trim()).filter(Boolean);
    const errors = {};
    if (!releases.some(release => release.id === data.releaseId)) errors.releaseId = 'Выберите невыпущенный релиз';
    if (!description || description.length > 5000) errors.description = 'Укажите описание от 1 до 5000 символов';
    if (!links.length || links.length > 20 || links.some(link => link.length > 2048 || !httpsLink(link))) {
      errors.links = 'Укажите от 1 до 20 HTTPS-ссылок до 2048 символов каждая';
    }
    if (Object.keys(errors).length) {
      formErrors(new ApiError(400, {message: 'Проверьте поля исправления.', fields: errors}), form);
      return;
    }
    button.disabled = true;
    button.textContent = 'Отправка…';
    try {
      await api(`/bugs/${bug.id}/submit`, {
        method: 'POST',
        body: {expectedRevision: bug.revision, releaseId: data.releaseId, description, links}
      });
      try { sessionStorage.removeItem(key); } catch {}
      if (version === renderVersion) location.hash = '#bug/' + bug.id;
    } catch (error) {
      if (version !== renderVersion) return;
      if (error.status === 401) { handleError(error); return; }
      const uncertain = !(error instanceof ApiError) || error.status === 0 || error.status >= 500;
      formErrors(uncertain ? new ApiError(error.status || 0, {
        message: 'Результат отправки не подтверждён. Черновик сохранён. Загрузите актуальные данные перед повтором.'
      }) : error, form);
      button.textContent = 'Передать на проверку';
      if (error.status === 409 || uncertain) reload.hidden = false;
      else button.disabled = false;
    }
  });
}

function workflowButtons(bug, project) {
  return `
    ${canTakeBug(bug, project)
      ? '<button class="btn" type="button" data-workflow="take">Взять в работу</button>'
      : ''}

    ${canRefuseBug(bug, project)
      ? `<a class="btn secondary" href="#bug/${bug.id}/refuse">
           Отказаться от выполнения
         </a>`
      : ''}

    ${canResumeBug(bug, project)
      ? '<button class="btn" type="button" data-workflow="resume">Продолжить работу</button>'
      : ''}
  `;
}

function workflowScreen(bug, project)
{
  if (bug.status === 'REJECTED') return 'S18';
  if (bug.status === 'IN_PROGRESS') return 'S11';
  if (bug.status === 'IN_REVIEW') return 'S13';
  if (bug.status === 'RETURNED') return 'S15';

  if (bug.status === 'OPEN') {
    return project.myRoles.includes('MANAGER') ? 'S10M' : 'S10';
  }

  return 'S08';
}

function bindWorkflowButtons(bug, version) {
  const buttons = [
    ...document.querySelectorAll('[data-workflow]')
  ];

  for (const button of buttons) {
    button.addEventListener('click', async () => {
      if (button.disabled) return;

      const operation = button.dataset.workflow;
      const originalText = button.textContent;

      buttons.forEach(item => item.disabled = true);
      button.textContent = 'Сохранение…';

      try {
        await api(`/bugs/${bug.id}/${operation}`, {
          method: 'POST',
          body: {
            expectedRevision: bug.revision
          }
        });

        if (version !== renderVersion) return;

        await render();
      } catch (error) {
        if (version !== renderVersion) return;

        if (error.status === 401) {
          handleError(error);
          return;
        }

        const uncertain = !(error instanceof ApiError) || error.status === 0 || error.status >= 500;

        showPageError(
          uncertain
            ? 'Результат действия не подтверждён. Загрузите актуальную карточку перед повтором.'
            : error.message
        );

        button.textContent = originalText;

        if (error.status === 409 || uncertain) {
          if (!document.querySelector('#reload-workflow')) {
            const reload = document.createElement('button');

            reload.id = 'reload-workflow';
            reload.type = 'button';
            reload.className = 'btn secondary';
            reload.textContent = 'Загрузить актуальную карточку';

            reload.addEventListener('click', () => render());

            document.querySelector('#page-error').after(reload);
          }
        } else {
          buttons.forEach(item => item.disabled = false);
        }
      }
    });
  }
}

async function bugCard(bugId,version) {
  const bug=await api('/bugs/'+bugId);const project=await api('/projects/'+bug.projectId);if(version!==renderVersion)return;
  selectedProject=project;document.title=`${bug.code} | BugTrack`;
  const screen = workflowScreen(bug, project);
  const fixes = await api('/bugs/' + bugId + '/fixes');
  if (version !== renderVersion) return;
  shell(`<h1>${esc(bug.code)} ${esc(bug.title)}</h1><p class="status-line"><span>Статус: ${labels.status[bug.status]}</span><span>Приоритет: ${labels.priority[bug.priority]}</span></p>
    <div class="card-grid"><dl class="details">${detail('Описание',bug.description)}${detail('Шаги воспроизведения',bug.steps)}${detail('Ожидаемый результат',bug.expected)}${detail('Фактический результат',bug.actual)}${detail('Окружение',bug.environment)}</dl>
    <dl class="details">${detail('Автор',bug.author)}${detail('Серьёзность',labels.severity[bug.severity])}${detail('Исполнитель',bug.assignee || 'Не назначен')}${detail('Проверяющий',bug.reviewer||'Не назначен')}${detail('Целевой релиз',bug.targetReleaseVersion || 'Не выбран')}${detail('Дедлайн',planDate(bug.deadline))}${bug.targetReleaseId ? detail('Мешает выпуску', bug.blocksRelease ? 'Да' : 'Нет') + detail('Основание', bug.basis) : ''}${detail('Создан (Москва)',date(bug.createdAt))}</dl></div>
    ${bug.status === 'REJECTED'
      ? `<dl class="details">${detail('Резолюция', rejectionLabels[bug.resolution])}</dl>` : ''}
    ${bug.status === 'REJECTED' && bug.relatedBugId
      ? `<p>Исходный баг: <a href="#bug/${esc(bug.relatedBugId)}">${esc(bug.relatedBugCode)}</a></p>` : ''}
    ${fixesSection(fixes, bug)}
    <div class="actions">
      ${canSubmitFix(bug, project)
        ? `<a class="btn" href="#bug/${bug.id}/submit">Передать исправление</a>` : ''}
      ${workflowButtons(bug, project)}
      ${canConfirmBug(bug, project)
      ? `<a class="btn" href="#bug/${bug.id}/confirm">Подтвердить и запланировать</a>` : ''}
      ${canEditPlan(bug, project)
      ? `<a class="btn" href="#bug/${bug.id}/plan">Изменить план</a>` : ''}
      ${canConfirmBug(bug, project)
      ? `<a class="btn" href="#bug/${bug.id}/reject">Отклонить</a>` : ''}
      <a class="btn secondary" href="#bug/${bug.id}/history">История</a>
      <a class="btn secondary" href="#project/${bug.projectId}">К списку</a>
    </div>`, screen, 'bugs');
  bindWorkflowButtons(bug, version);
}

function canConfirmBug(bug, project) {
  return bug.status === 'NEW' && project.myRoles.includes('MANAGER');
}

function canEditPlan(bug, project) {
  return project.myRoles.includes('MANAGER') &&
      ['OPEN', 'IN_PROGRESS', 'RETURNED'].includes(bug.status);
}

async function confirmBug(bugId, version, editing = false) {
  const bug = await api('/bugs/' + bugId);
  const project = await api('/projects/' + bug.projectId);
  if (version !== renderVersion) return;

  selectedProject = project;
  document.title = `Планирование ${bug.code} | BugTrack`;
  const heading = `<h1>Планирование ${esc(bug.code)}</h1>`;
  const back = `<a class="btn secondary" href="#bug/${bug.id}">Отмена</a>`;
  const allowed = editing ? canEditPlan(bug,  project) : canConfirmBug(bug, project);

  if (!allowed) {
    shell(`${heading}<p>Действие недоступно для текущей роли или статуса</p>${back}`, 'S09', 'bugs');
    return;
  }

  const releases = await  api('/projects/' + bug.projectId + '/releases');
  if (version !== renderVersion) return;

  const releaseItems = {'': 'Выберите релиз'};
  for (const release of releases) {
    if (!release.released) {
      releaseItems[release.id] = `${release.version}, ${planDate(release.plannedDate)}`;
    }
  }
  if (Object.keys(releaseItems).length === 1) {
    shell(`${heading}<p>У проекта нет невыпущенных релизов.</p>${back}`, 'S09', 'bugs');
    return;
  }
  const reviewers = {'' : 'Выберите проверяющего'};
  const assignees = {'' : 'Не назначен'};

  for (const member of project.members) {
    if (member.roles.includes('MANAGER') || member.roles.includes('TESTER')) {
      reviewers[member.id] = member.name;
    }
    if (member.roles.includes('DEVELOPER')) {
      assignees[member.id] = member.name;
    }
  }

  shell(`${heading}<form id="confirm-form" class="form">
  ${field('blocksRelease', 'Мешает выпуску', {required: true, items: {'': 'Выберите', true: 'Да', false: 'Нет'},value: editing ? String(bug.blocksRelease) : ''})}
  ${field('priority', 'Приоритет', {required: true, items: labels.priority, value: bug.priority})}
  ${field('targetReleaseId', 'Целевой релиз', {required: true, items: releaseItems, value: editing ? bug.targetReleaseId : ''})}
  ${field('deadline', 'Дедлайн', {type: 'date', required: true, value: editing ? bug.deadline : ''})}
  ${field('assigneeId', 'Исполнитель', {items: assignees, value: editing ? (bug.assigneeId ?? '') : ''})}
  ${field('reviewerId', 'Проверяющий', {required: true, items: reviewers, value: bug.reviewerId})}
  ${field('basis', 'Основание', {required: true, rows: true, max: 2000})}
  <p>Дедлайн должен быть с сегодняшнего дня по дату релиза. Исполнителя можно выбрать позже.</p>
  <p id="plan-recommendation" aria-live="polite"></p>
  <p class="message" role="alert" tabindex="-1"></p>
  <div class="actions"><button class="btn" type="submit">Сохранить</button>${back}</div>
</form>`, 'S09', 'bugs');

  const form = document.querySelector('#confirm-form');
  const showRecommendation = () => {
    const values = new FormData(form);
    const impact = values.get('blocksRelease');
    const release = releases.find(item => item.id === values.get('targetReleaseId'));
    const output = form.querySelector('#plan-recommendation');
    if (impact === '') {
      output.textContent = 'Укажи, мешает ли баг выпуску, чтобы увидеть рекомендацию';
      return;
    }
    const bySeverity = impact === 'true'
        ? {BLOCKER: 'URGENT', CRITICAL: 'HIGH', MAJOR: 'NORMAL', MINOR: 'NORMAL'} :
        {BLOCKER: 'HIGH', CRITICAL: 'NORMAL', MAJOR: 'LOW', MINOR: 'LOW'};

    const priority = bySeverity[bug.severity];
    const days = {URGENT: 2, HIGH: 5, NORMAL: 10}[priority];

    let deadline = release?.plannedDate;
    if (release && days !== undefined) {
      const parts = new Intl.DateTimeFormat('en', {
        timeZone: 'Europe/Moscow',
        year: 'numeric',
        month: '2-digit',
        day: '2-digit'
      }).formatToParts(new Date());

      const get = type => Number(parts.find(parts => parts.type === type).value);
      const suggested = new Date(Date.UTC(
          get('year'), get('month') - 1, get('day') + days
      )).toISOString().slice(0,10);
      if (suggested < deadline) {
        deadline = suggested;
      }
    }

    output.textContent = `Рекомендация - ${labels.priority[priority]}` +
        (deadline ? `, до ${planDate(deadline)}.` : '. Выбери релиз для рекомендации срока');
  };
  form.addEventListener('change', showRecommendation);
  showRecommendation();

  const button = form.querySelector('button[type=submit]');
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (button.disabled) return;

    const values = Object.fromEntries(new FormData(form));
    const body = {
      ...values,
      expectedRevision: bug.revision,
      basis: values.basis.trim(),
      assigneeId: values.assigneeId || null,
      blocksRelease: values.blocksRelease === 'true'
    };

    button.disabled = true;
    button.textContent = 'Сохранение...';

    try {
      await api('/bugs/' + bug.id + (editing ? '/plan' : '/confirm'), {method: editing ? 'PUT'
            : 'POST', body});
      if (version === renderVersion) location.hash = '#bug/' + bug.id;
    } catch (error) {
      if (version !== renderVersion) return;

      if (error.status === 401) {
        handleError(error);
      } else {
        formErrors(error, form);
        button.disabled = false;
        button.textContent = 'Сохранить';
      }
    }
  });
}

const rejectionLabels = {
  DUPLICATE: 'Дубликат',
  CANNOT_REPRODUCE: 'Не воспроизводится',
  NOT_A_BUG: 'Не баг',
  WONT_FIX: 'Не будет исправлен'
};

async function rejectBug(bugId, version) {
  const bug = await api('/bugs/' + bugId);
  const project = await api('/projects/' + bug.projectId);
  if (version !== renderVersion) return;
  selectedProject = project;

  const back = `<a class="btn secondary" href="#bug/${bug.id}">Отмена</a>`;
  if (!canConfirmBug(bug, project)) {
    shell(`<h1>Отклонение бага</h1><p>Действие недоступно.</p>${back}`, 'S17', 'bugs');
    return;
  }

  document.title = `Отклонение ${bug.code} | BugTrack`;
  shell(`<h1>Отклонение ${esc(bug.code)}</h1>
    <form id="reject-form" class="form">
      ${field('resolution', 'Резолюция', {
    required: true, items: {'': 'Выберите резолюцию', ...rejectionLabels}
  })}
      <div id="duplicate-block" hidden>
        ${field('duplicateCode', 'Номер исходного бага', {max: 32})}
      </div>
      ${field('reason', 'Причина', {required: true, rows: true, max: 2000})}
      <p class="message" role="alert" tabindex="-1"></p>
      <div class="actions"><button class="btn" type="submit">Отклонить</button>${back}</div>
    </form>`, 'S17', 'bugs');

  const form = document.querySelector('#reject-form');
  const resolution = form.elements.namedItem('resolution');
  const duplicateCode = form.elements.namedItem('duplicateCode');
  const button = form.querySelector('button[type=submit]');
  const toggleDuplicate = () => {
    const duplicate = resolution.value === 'DUPLICATE';
    form.querySelector('#duplicate-block').hidden = !duplicate;
    duplicateCode.required = duplicate;
    duplicateCode.disabled = !duplicate;
  };
  resolution.addEventListener('change', toggleDuplicate);
  toggleDuplicate();

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (button.disabled) return;
    const values = new FormData(form);
    button.disabled = true;

    try {
      await api('/bugs/' + bug.id + '/reject', {
        method: 'POST',
        body: {
          expectedRevision: bug.revision,
          resolution: values.get('resolution'),
          reason: values.get('reason').trim(),
          duplicateCode: values.get('duplicateCode')
        }
      });
      if (version === renderVersion) location.hash = '#bug/' + bug.id;
    } catch (error) {
      if (version !== renderVersion) return;
      if (error.status === 401) handleError(error);
      else formErrors(error, form);
      button.disabled = false;
    }
  });
}

async function refuseBug(bugId, version) {
  const bug = await api('/bugs/' + bugId);
  const project = await api('/projects/' + bug.projectId);

  if (version !== renderVersion) return;

  selectedProject = project;
  document.title = `Отказ от выполнения ${bug.code} | BugTrack`;

  const draftKey = `bugtrack.refuse.${user.id}.${bug.id}`;
  const back = `
    <a class="btn secondary" href="#bug/${bug.id}">Отмена</a>
  `;

  let draft = '';

  try {
    draft = sessionStorage.getItem(draftKey) || '';
  } catch {}

  if (!canRefuseBug(bug, project)) {
    shell(`
      <h1>Отказ от выполнения ${esc(bug.code)}</h1>
      <p>Действие недоступно для текущего участника или статуса.</p>

      ${draft
        ? `<p>Сохранённая причина:</p>
           <pre class="saved-reason">${esc(draft)}</pre>`
        : ''}

      ${back}
    `, 'S22', 'bugs');

    return;
  }

  shell(`
    <h1>Отказ от выполнения ${esc(bug.code)}</h1>

    <p>
      После отказа: статус «Открыт», исполнитель не назначен.
      Проверяющий и план сохраняются.
    </p>

    <form id="refuse-form" class="form" novalidate>
      <div class="field refuse-reason">
        <label for="reason">Причина *</label>

        <textarea
          id="reason"
          name="reason"
          maxlength="2000"
          required
          aria-describedby="reason-error"
        >${esc(draft)}</textarea>

        <p class="field-error" id="reason-error"></p>
      </div>

      <p class="message" role="alert" tabindex="-1"></p>

      <div class="actions">
        <button class="btn" type="submit">
          Подтвердить отказ
        </button>
      </div>

      <div class="actions">
        ${back}

        <button
          class="btn secondary"
          type="button"
          id="reload-refuse"
          hidden
        >Загрузить актуальные данные</button>
      </div>
    </form>
  `, 'S22', 'bugs');

  const form = document.querySelector('#refuse-form');
  const reason = form.elements.namedItem('reason');
  const submit = form.querySelector('button[type=submit]');
  const reload = form.querySelector('#reload-refuse');

  const saveDraft = () => {
    try {
      sessionStorage.setItem(draftKey, reason.value);
    } catch {}
  };

  reason.addEventListener('input', saveDraft);

  reload.addEventListener('click', () => {
    saveDraft();
    render();
  });

  form.addEventListener('submit', async event => {
    event.preventDefault();

    if (submit.disabled) return;

    saveDraft();

    const text = reason.value.trim();

    if (!text || text.length > 2000) {
      formErrors(new ApiError(400, {
        message: 'Проверьте причину отказа.',
        fields: {
          reason: 'Укажите причину от 1 до 2000 символов'
        }
      }), form);

      return;
    }

    submit.disabled = true;
    submit.textContent = 'Сохранение…';

    try {
      await api(`/bugs/${bug.id}/refuse`, {
        method: 'POST',
        body: {
          expectedRevision: bug.revision,
          reason: text
        }
      });

      try {
        sessionStorage.removeItem(draftKey);
      } catch {}

      if (version === renderVersion) {
        location.hash = '#bug/' + bug.id;
      }
    } catch (error) {
      if (version !== renderVersion) return;

      if (error.status === 401) {
        handleError(error);
        return;
      }

      const uncertain = !(error instanceof ApiError) || error.status === 0 || error.status >= 500;

      formErrors(
        uncertain
          ? new ApiError(error.status, {
              message: 'Результат отказа не подтверждён. Причина сохранена; загрузите актуальные данные.'
            })
          : error,
        form
      );

      submit.textContent = 'Подтвердить отказ';

      if (error.status === 409 || uncertain) {
        reload.hidden = false;
      } else {
        submit.disabled = false;
      }
    }
  });
}

async function history(bugId, version) {
  const [bug, entries, fixes] = await Promise.all([
    api('/bugs/' + bugId), api('/bugs/' + bugId + '/history'), api('/bugs/' + bugId + '/fixes')
  ]);
  const project = await api('/projects/' + bug.projectId);
  if (version !== renderVersion) return;
  selectedProject = project;
  document.title = `История ${bug.code} | BugTrack`;

  const actionLabels = {
    CREATED: 'создал баг со статусом «Новый»',
    CONFIRMED: 'подтвердил баг и перевёл его в статус «Открыт»',
    PLAN_UPDATED: 'изменил план',
    REJECTED: 'отклонил баг',
    TAKEN: 'взял баг в работу',
    REFUSED: 'освободил баг и перевёл его в статус «Открыт»',
    RESUMED: 'продолжил работу над возвращённым багом',
    FIX_SUBMITTED: 'передал исправление на проверку',
    MEMBERSHIP_CHANGED: 'изменил назначения из-за изменения участия'
  };

  const rows = entries.map(h => `
    <li>
      <time datetime="${esc(h.at)}">${date(h.at)} (Москва)</time>
      <p>${esc(h.actor)} ${esc(actionLabels[h.action] || h.action)}.</p>
      ${h.action === 'PLAN_UPDATED'
      ? `<p>Было: ${esc(h.before)}</p><p>Стало: ${esc(h.after)}</p>` : ''}
      ${h.comment ? `<p>${esc(h.comment)}</p>` : ''}
    </li>`).join('');

  shell(`<h1>История ${esc(bug.code)}</h1>
    ${fixesSection(fixes, bug)}
    <ul class="history">${rows}</ul>
    <a class="btn secondary" href="#bug/${bugId}">К карточке</a>`, 'history', 'bugs');
}


function teamRoleField(selected = ['DEVELOPER']) {
  const values = Object.keys(labels.role);
  const variants = {};
  for (let mask = 1; mask < (1 << values.length); mask++) {
    const roles = values.filter((_, i) => mask & (1 << i));
    variants[roles.slice().sort().join(',')] = roles.map(r => labels.role[r]).join(', ');
  }
  return field('roles', 'Роли', {
    items: variants, value: selected.slice().sort().join(','), required: true
  });
}

function selectedTeamRoles(form) {
  return form.elements.namedItem('roles').value.split(',');
}

async function teamProject(projectId, version) {
  const project = await api('/projects/' + projectId);
  if (version !== renderVersion) return null;
  if (!project.myRoles.includes('MANAGER')) {
    throw new ApiError(403, {message: 'Управлять участниками может только руководитель.'});
  }
  selectedProject = project;
  return project;
}

async function teamSettings(projectId, version) {
  const project = await teamProject(projectId, version);
  if (!project) return;
  const releases = await api('/projects/' + projectId + '/releases');
  if (version !== renderVersion) return;
  document.title = 'Настройки проекта | BugTrack';
  shell(`<h1>Настройки проекта</h1>
    <p>Участники</p>
    <p>${project.members.map(m =>
      `${esc(m.name)} — ${m.roles.map(r => esc(labels.role[r])).join(', ')}.`
    ).join(' ')}</p>
    <div class="actions">
      <a class="btn" href="#project/${projectId}/invite">Пригласить участника</a>
      <a class="btn secondary" href="#project/${projectId}/remove-member">Исключить участника</a>
      <a class="btn secondary" href="#project/${projectId}/member-roles">Изменить роли</a>
    </div>
    <p>Релизы</p>
    ${releases.length ? releases.map(r =>
      `<p>${esc(r.version)} — ${planDate(r.plannedDate)}, ${r.released ? 'выпущен' : 'не выпущен'}.</p>`
    ).join('') : '<p>Релизы пока не добавлены.</p>'}
    <a class="btn secondary" href="#project/${projectId}">К багам</a>`, 'S05', 'settings');
}

async function teamInvitations(projectId, version) {
  if (!await teamProject(projectId, version)) return;
  const invites = await api('/projects/' + projectId + '/invitations');
  if (version !== renderVersion) return;
  document.title = 'Приглашение участника | BugTrack';
  shell(`<h1>Приглашение участника</h1>
    <p>Ссылка действует семь дней с момента создания.</p>
    <p>Приглашённый входит в свой аккаунт и подтверждает вступление.
       Отозванная или истёкшая ссылка не добавляет участника.</p>
    <form class="form" id="invite-form" novalidate>
      ${teamRoleField()}
      <p class="message" role="alert" tabindex="-1"></p>
      <button class="btn" type="submit">Создать приглашение</button>
    </form>
    <section class="team-stack" id="created-invite" aria-live="polite"></section>
    <section class="team-stack" id="invites"></section>
    <a class="btn secondary" href="#project/${projectId}/settings">К настройкам</a>`, 'S19', 'settings');

  const form = document.querySelector('#invite-form');
  const box = document.querySelector('#invites');
  let freshId = null;
  const draw = () => {
    box.innerHTML = invites.map(i => `
      <div class="team-stack">
        <p>${i.roles.map(r => esc(labels.role[r])).join(', ')}.
           Создано: ${date(i.createdAt)}. Действует до: ${date(i.expiresAt)}.</p>
        ${i.revoked ? '<p>Приглашение отозвано.</p>' :
          new Date(i.expiresAt) <= new Date() ? '<p>Срок действия истёк.</p>' :
          `<button class="btn" type="button" data-revoke="${i.id}">Отозвать приглашение</button>`}
      </div>`).join('');
  };
  draw();
  form.addEventListener('submit', async event => {
    event.preventDefault();
    const button = form.querySelector('button');
    if (button.disabled) return;
    button.disabled = true;
    try {
      const invite = await api('/projects/' + projectId + '/invitations', {
        method: 'POST', body: {roles: selectedTeamRoles(form)}
      });
      if (version !== renderVersion) return;
      freshId = invite.id;
      const link = new URL(location.pathname, location.origin);
      link.hash = 'invite/' + invite.token;
      document.querySelector('#created-invite').innerHTML = `
        <p>Ссылка создана ${date(invite.createdAt)}, действует до ${date(invite.expiresAt)}.</p>
        <div class="field"><label for="invite-link">Ссылка приглашения</label>
          <input id="invite-link" readonly value="${esc(link.href)}"></div>
        <p>Скопируйте ссылку. После обновления страницы она не показывается повторно.</p>`;
      document.querySelector('#invite-link').addEventListener('click', e => e.target.select());
      invites.unshift(invite);
      form.elements.namedItem('roles').disabled = true;
      button.hidden = true;
      form.querySelector('[role=alert]').textContent = '';
      draw();
    } catch (error) {
      if (version !== renderVersion) return;
      if (error.status === 401) handleError(error);
      else formErrors(error, form);
    } finally { button.disabled = false; }
  });
  box.addEventListener('click', async event => {
    const button = event.target.closest('[data-revoke]');
    if (!button || button.disabled) return;
    if (!confirm('Отозвать приглашение? По этой ссылке больше нельзя будет вступить.')) return;
    button.disabled = true;
    try {
      await api(`/projects/${projectId}/invitations/${button.dataset.revoke}/revoke`, {method: 'POST'});
      if (version !== renderVersion) return;
      invites.find(i => i.id === button.dataset.revoke).revoked = true;
      if (freshId === button.dataset.revoke) document.querySelector('#created-invite').innerHTML = '';
      draw();
    } catch (error) {
      if (version === renderVersion) { handleError(error); button.disabled = false; }
    }
  });
}

async function acceptTeamInvitation(token, version) {
  selectedProject = null;
  const invitation = await api('/invitations/' + encodeURIComponent(token));
  if (version !== renderVersion) return;
  document.title = 'Вступление в проект | BugTrack';
  shell(`<h1>Приглашение в проект ${esc(invitation.projectName)}</h1>
    <p>Роли: ${invitation.roles.map(r => esc(labels.role[r])).join(', ')}.</p>
    <p>Действует до ${date(invitation.expiresAt)}.</p>
    <p>Вы вошли как ${esc(user.name)}.
       Если вы уже участвуете в проекте, ваши роли сохранятся.</p>
    <button class="btn" id="accept-invite" type="button">Подтвердить вступление</button>
    <a class="btn secondary" href="#projects">Мои проекты</a>`, 'S19');
  document.querySelector('#accept-invite').addEventListener('click', async event => {
    const button = event.currentTarget;
    if (button.disabled) return;
    button.disabled = true;
    try {
      const result = await api('/invitations/' + encodeURIComponent(token) + '/accept', {method: 'POST'});
      if (version === renderVersion) location.hash = 'project/' + result.projectId;
    } catch (error) {
      if (version === renderVersion) { handleError(error); button.disabled = false; }
    }
  });
}

async function changeTeamMember(projectId, version, removing) {
  const project = await teamProject(projectId, version);
  if (!project) return;
  const team = await api('/projects/' + projectId + '/members');
  if (version !== renderVersion) return;
  const title = removing ? 'Исключение участника' : 'Изменение ролей';
  document.title = title + ' | BugTrack';
  shell(`<h1>${title}</h1>
    <p id="member-impact" aria-live="polite"></p>
    <p>Авторство и история сохранятся. Нельзя исключить последнего руководителя
       или снять его роль. Для передачи проверок необходима допустимая замена.</p>
    <form class="form team-member-form" id="member-form" novalidate>
      ${field('memberId', 'Участник', {required: true,
        items: Object.fromEntries(team.map(m => [m.id,
          m.name + ', ' + m.roles.map(r => labels.role[r]).join(', ')]))})}
      ${removing ? field('reason', 'Причина', {rows: true, required: true, max: 2000}) : teamRoleField()}
      <div class="team-stack" id="review-replacements"></div>
      <p class="message" role="alert" tabindex="-1"></p>
      <div class="actions"><button class="btn" type="submit" disabled>${removing ? 'Исключить участника' : 'Сохранить роли'}</button></div>
      <div class="actions"><a class="btn secondary" href="#project/${projectId}/settings">Отмена</a></div>
    </form>`, removing ? 'S20' : 'S05', 'settings');
  const form = document.querySelector('#member-form');
  const button = form.querySelector('[type=submit]');
  const memberSelect = form.elements.namedItem('memberId');
  let impact = null;
  let requestNumber = 0;
  let saving = false;

  function showImpact() {
    if (!impact) return;
    const roles = removing ? [] : selectedTeamRoles(form);
    const losesDeveloper = removing ||
      impact.member.roles.includes('DEVELOPER') && !roles.includes('DEVELOPER');
    const losesReviewer = removing ||
      impact.member.roles.some(r => ['TESTER', 'MANAGER'].includes(r)) &&
      !roles.some(r => ['TESTER', 'MANAGER'].includes(r));
    const freed = losesDeveloper ? impact.bugs.filter(b => b.assignee) : [];
    document.querySelector('#member-impact').textContent = freed.length
      ? 'Будут открыты без исполнителя: ' + freed.map(b => b.code).join(', ') +
        '. Если баг на проверке, попытка прервётся; потребуется новая.'
      : 'Назначения исполнителя сохранятся.';
    const reviewBugs = losesReviewer ? impact.bugs.filter(b => b.reviewer) : [];
    document.querySelector('#review-replacements').innerHTML = reviewBugs.length
      ? reviewBugs.map(b => {
          const candidates = team.filter(m => m.id !== impact.member.id && m.id !== b.assigneeId &&
            m.roles.some(r => ['TESTER', 'MANAGER'].includes(r)));
          return field('replacement-' + b.bugId, 'Замена проверяющего — ' + esc(b.code), {
            required: true, items: {'': 'Выберите замену',
              ...Object.fromEntries(candidates.map(m => [m.id, m.name]))}
          });
        }).join('')
      : '<div class="field"><label for="no-replacement">Замена проверяющего</label><select id="no-replacement" disabled><option>Не требуется</option></select></div>';
  }

  async function loadImpact() {
    const request = ++requestNumber;
    impact = null;
    button.disabled = true;
    const memberId = memberSelect.value;
    try {
      const result = await api(`/projects/${projectId}/members/${memberId}/impact`);
      if (version !== renderVersion || request !== requestNumber) return;
      impact = result;
      if (!removing) form.elements.namedItem('roles').value =
        result.member.roles.slice().sort().join(',');
      showImpact();
      button.disabled = false;
    } catch (error) {
      if (version === renderVersion && request === requestNumber) handleError(error);
    }
  }
  memberSelect.addEventListener('change', loadImpact);
  if (!removing) form.elements.namedItem('roles').addEventListener('change', showImpact);
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (saving || !impact || button.disabled) return;
    const replacements = {};
    for (const select of form.querySelectorAll('select[name^="replacement-"]')) {
      if (!select.value) {
        formErrors(new ApiError(400, {message: 'Выберите замену для каждой проверки.'}), form);
        select.focus();
        return;
      }
      replacements[select.name.slice('replacement-'.length)] = select.value;
    }
    const body = {expectedRevision: impact.member.revision, replacements};
    if (removing) {
      body.reason = form.elements.namedItem('reason').value.trim();
      if (!body.reason) {
        formErrors(new ApiError(400, {message: 'Укажите причину исключения.',
          fields: {reason: 'Укажите причину'}}), form);
        return;
      }
      if (!confirm('Исключить ' + impact.member.name + ' из проекта?')) return;
    } else body.roles = selectedTeamRoles(form);
    saving = true;
    const memberId = impact.member.id;
    form.querySelectorAll('input,select,textarea,button').forEach(el => el.disabled = true);
    try {
      await api(`/projects/${projectId}/members/${memberId}/${removing ? 'remove' : 'roles'}`, {
        method: removing ? 'POST' : 'PUT', body
      });
      if (version !== renderVersion) return;
      location.hash = memberId === project.myMemberId
        ? 'projects' : 'project/' + projectId + '/settings';
    } catch (error) {
      if (version !== renderVersion) return;
      form.querySelectorAll('input,select,textarea,button').forEach(el => el.disabled = false);
      if (error.status === 401) handleError(error);
      else {
        formErrors(error, form);
        if (error.status === 409) {
          form.querySelector('[role=alert]').textContent +=
            ' Обновите страницу и заново проверьте назначения.';
        }
      }
    } finally { saving = false; }
  });
  await loadImpact();
}

function handleError(error){
  if(error.status===401){user=null;selectedProject=null;login('Сеанс завершён. Войдите снова.');}
  else showPageError(error.message);
}

async function render(){
  const version=++renderVersion;
  if(!user){login();return;}
  const parts=location.hash.slice(1).split('/');
  shell('<p role="status">Загрузка…</p>');
  try{
    if (parts[0] === 'invite' && parts[1]) {
      await acceptTeamInvitation(parts[1], version);
    } else if (parts[0] === 'project' && parts[1]) {
      if (parts[2] === 'new') await newBug(parts[1], version);
      else if (parts[2] === 'settings') await teamSettings(parts[1], version);
      else if (parts[2] === 'invite') await teamInvitations(parts[1], version);
      else if (parts[2] === 'remove-member') await changeTeamMember(parts[1], version, true);
      else if (parts[2] === 'member-roles') await changeTeamMember(parts[1], version, false);
      else await bugList(parts[1], version);
    } // S20: участники и роли подключены
    else if (parts[0] === 'bug' && parts[1]) {
      if (parts[2] === 'history') await history(parts[1], version);
      else if (parts[2] === 'confirm') await confirmBug(parts[1], version);
      else if (parts[2] === 'plan') await confirmBug(parts[1], version, true);
      else if (parts[2] === 'reject') await rejectBug(parts[1], version);
      else if (parts[2] === 'refuse') await refuseBug(parts[1], version);
      else if (parts[2] === 'submit') await submitFix(parts[1], version);
      else await bugCard(parts[1], version);
    }
    else await projects(version);
  }catch(error){if(version!==renderVersion)return;handleError(error);if(user){document.querySelector('main').insertAdjacentHTML('beforeend','<a class="btn secondary" href="#projects">Мои проекты</a>');}}
}

window.addEventListener('hashchange',()=>render());
try{user=await api('/auth/me');}catch(error){if(error.status!==401){shell('<h1>BugTrack</h1><p class="message" role="alert">Не удалось загрузить приложение. Обновите страницу после восстановления связи с сервером.</p>');throw error;}}
await render();