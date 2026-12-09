const events = {
  CREATED: 'Создан баг', CONFIRMED: 'Баг подтверждён', PLAN_UPDATED: 'Изменён план бага',
  TAKEN: 'Баг взят в работу', REFUSED: 'Исполнитель отказался от бага',
  FIX_SUBMITTED: 'Исправление передано на проверку', REJECTED: 'Баг отклонён',
  REVIEWER_REPLACED: 'Вам передана проверка', JOINED: 'Участник вступил в проект',
  REACTIVATED: 'Участие восстановлено', MEMBER_REMOVED: 'Участник исключён',
  ROLES_CHANGED: 'Изменены роли участника', DEADLINE_TOMORROW: 'Дедлайн бага завтра',
  RESTORED: 'Баг восстановлен', REOPENED: 'Баг переоткрыт', RETURNED: 'Исправление возвращено',
  FIX_ACCEPTED: 'Исправление принято', COMMENT_ADDED: 'Добавлен комментарий',
  RELEASE_MOVED: 'Баг перенесён в следующий релиз', RELEASE_PUBLISHED: 'Релиз выпущен',
  OVERDUE: 'Дедлайн бага просрочен'
};

function pageNumber(params) {
  const value = Number(params.get('page') || 0);
  return Number.isInteger(value) && value >= 0 && value <= 100000 ? value : 0;
}

function paging(page, pages, link) {
  if (pages <= 1) return '';
  return `${page > 0 ? `<a class="btn secondary" href="${link(page - 1)}">Назад</a>` : ''}
    <span>Страница ${page + 1} из ${pages}</span>
    ${page + 1 < pages ? `<a class="btn secondary" href="${link(page + 1)}">Далее</a>` : ''}`;
}

function releaseOptions(releases) {
  return {'': 'Все релизы', ...Object.fromEntries(releases.map(release => [release.id, release.version]))};
}

export async function showSummary(ctx, projectId) {
  const {api, shell, esc, labels, planDate, field} = ctx;
  const releaseId = new URLSearchParams(location.hash.split('?')[1] || '').get('releaseId') || '';
  const scope = releaseId ? '?releaseId=' + encodeURIComponent(releaseId) : '';
  const listUrl = (filters = {}) => {
    const params = new URLSearchParams(filters);
    if (releaseId) params.set('releaseId', releaseId);
    return '#project/' + projectId + (params.size ? '?' + params : '');
  };
  const [project, summary, releases] = await Promise.all([
    api('/projects/' + projectId), api(`/projects/${projectId}/summary${scope}`), api('/projects/' + projectId + '/releases')
  ]);
  if (!ctx.isCurrent()) return;
  ctx.selectProject(project);
  document.title = 'Сводка | BugTrack';
  shell(`<h1>Сводка проекта ${esc(project.key)}</h1>
    ${field('releaseId', 'Релиз', {items: releaseOptions(releases), value: releaseId})}
    <section class="insight-summary">
      <a href="${listUrl()}">Всего багов: ${summary.total}</a>
      <p class="insight-statuses">${['OPEN', ...Object.keys(labels.status).filter(status => status !== 'OPEN')].map(status =>
        `<a href="${listUrl({status})}">${labels.status[status]}: ${summary.statuses[status] || 0}</a>`).join('. ')}.</p>
      <a href="${listUrl({overdue: true})}">Просрочено: ${summary.overdue}</a>
      <p class="insight-deadline">Ближайший дедлайн: ${planDate(summary.nearestDeadline)}</p>
    </section>
    <div class="actions"><a class="btn" href="${listUrl()}">Открыть список багов</a>
    <a class="btn secondary" href="#project/${projectId}/settings">Настройки проекта</a>
    <a class="btn secondary" href="#notifications?projectId=${encodeURIComponent(projectId)}">Уведомления</a></div>`, 'S27', 'bugs');
  document.querySelector('#releaseId').addEventListener('change', event => {
    const value = event.target.value;
    location.hash = 'project/' + projectId + '/summary' + (value ? '?releaseId=' + encodeURIComponent(value) : '');
  });
}

export async function showNotifications(ctx) {
  const {api, shell, esc, date} = ctx;
  const params = new URLSearchParams(location.hash.split('?')[1] || '');
  const requestedProject = params.get('projectId');
  const projectId = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(requestedProject || '') ? requestedProject : null;
  const page = pageNumber(params);
  const data = await api('/notifications?page=' + page);
  if (!ctx.isCurrent()) return;
  document.title = 'Уведомления | BugTrack';
  shell(`<h1>Уведомления</h1><p role="status">Непрочитанных: ${data.unread}</p>
    <div class="actions"><button class="btn secondary" id="read-all" ${data.unread ? '' : 'disabled'}>Прочитать все</button></div>
    <div class="insight-notifications">${data.items.length ? data.items.map(item =>
      `<article class="insight-notification ${item.read ? '' : 'is-unread'}">
        <p class="insight-event">${esc(events[item.event] || 'Изменения в проекте')}${item.read ? '' : ' · Новое'}</p>
        <p>${esc(item.code || '')} ${esc(item.title || '')}</p>
        <time class="insight-time" datetime="${esc(item.createdAt)}">${date(item.createdAt)}</time>
        <button class="btn secondary" type="button" data-notification="${item.id}">${item.bugId ? 'Открыть баг' : 'Открыть проект'}</button>
      </article>`).join('') : '<p class="empty">Уведомлений пока нет.</p>'}</div>
    <div class="pagination">${paging(page, data.totalPages, n => '#notifications?' + new URLSearchParams(projectId ? {page: n, projectId} : {page: n}))}</div>
    <a class="btn secondary" href="${projectId ? `#project/${projectId}` : '#projects'}">${projectId ? 'К списку багов' : 'Мои проекты'}</a>`, 'S26');
  for (const button of document.querySelectorAll('[data-notification]')) {
    button.addEventListener('click', async () => {
      button.disabled = true;
      try {
        const target = await api(`/notifications/${button.dataset.notification}/open`, {method: 'POST'});
        if (ctx.isCurrent()) location.hash = target.bugId ? 'bug/' + target.bugId : 'project/' + target.projectId;
      } catch (error) {
        if (ctx.isCurrent()) { button.disabled = false; ctx.handleError(error); }
      }
    });
  }
  document.querySelector('#read-all').addEventListener('click', async event => {
    event.currentTarget.disabled = true;
    try {
      await api('/notifications/read-all', {method: 'POST'});
      if (ctx.isCurrent()) await showNotifications(ctx);
    } catch (error) {
      if (ctx.isCurrent()) { document.querySelector('#read-all').disabled = false; ctx.handleError(error); }
    }
  });
}

export async function showBugList(ctx, projectId) {
  const {api, shell, field, esc, labels, planDate} = ctx;
  const [project, releases] = await Promise.all([
    api('/projects/' + projectId), api('/projects/' + projectId + '/releases')
  ]);
  if (!ctx.isCurrent()) return;
  ctx.selectProject(project);
  const params = new URLSearchParams(location.hash.split('?')[1] || '');
  const assignees = Object.fromEntries(project.members.filter(m => m.roles.includes('DEVELOPER')).map(m => [m.id, m.name]));
  document.title = `Баги ${project.key} | BugTrack`;
  shell(`<h1>Баги проекта ${esc(project.key)}</h1><form id="insight-filters" class="filters insight-filters" role="search">
    ${field('query', 'Поиск по номеру или заголовку', {type: 'search', value: params.get('query') || ''})}
    ${field('status', 'Статус', {items: {'': 'Все', ...labels.status}, value: params.get('status') || ''})}
    ${field('priority', 'Приоритет', {items: {'': 'Все', ...labels.priority}, value: params.get('priority') || ''})}
    ${field('assigneeId', 'Исполнитель', {items: {'': 'Все', ...assignees}, value: params.get('assigneeId') || ''})}
    ${field('releaseId', 'Релиз', {items: releaseOptions(releases), value: params.get('releaseId') || ''})}
    <label class="insight-overdue-filter"><input type="checkbox" name="overdue" value="true" ${params.get('overdue') === 'true' ? 'checked' : ''}> Только просроченные</label>
    <div class="actions"><button class="btn secondary" type="submit">Найти</button><button class="btn secondary" type="reset">Сбросить</button></div>
    </form><p id="list-status" role="status" aria-live="polite"></p>
    <div class="table-wrap" id="bug-table"></div><div class="pagination" id="pagination"></div>
    <div class="actions">${project.canCreateBug ? `<a class="btn" href="#project/${projectId}/new">Новый баг</a>` : ''}
    <a class="btn secondary" id="summary-link" href="#project/${projectId}/summary">Сводка</a>
    <a class="btn secondary" href="#notifications?projectId=${encodeURIComponent(projectId)}">Уведомления</a></div>`, 'S06', 'bugs');
  const form = document.querySelector('#insight-filters');
  let request = 0;
  async function load(page) {
    const current = ++request;
    const status = document.querySelector('#list-status');
    status.textContent = 'Загрузка…';
    const filter = new URLSearchParams(new FormData(form));
    for (const [key, value] of [...filter]) if (!value) filter.delete(key);
    filter.set('page', page);
    try {
      const data = await api(`/projects/${projectId}/bug-list?${filter}`);
      if (!ctx.isCurrent() || current !== request) return;
      window.history.replaceState(null, '', '#project/' + projectId + '?' + filter);
      const releaseId = filter.get('releaseId');
      document.querySelector('#summary-link').href = '#project/' + projectId + '/summary'
        + (releaseId ? '?releaseId=' + encodeURIComponent(releaseId) : '');
      status.textContent = `Найдено: ${data.total}`;
      document.querySelector('#bug-table').innerHTML = data.items.length ? `<table><thead><tr>
        <th>Номер</th><th>Заголовок</th><th>Статус</th><th>Приоритет</th><th>Исполнитель</th><th>Срок</th>
        </tr></thead><tbody>${data.items.map(bug => `<tr>
        <td><a href="#bug/${bug.id}">${esc(bug.code)}</a></td><td><a href="#bug/${bug.id}">${esc(bug.title)}</a></td>
        <td>${labels.status[bug.status]}</td><td>${labels.priority[bug.priority]}</td><td>${esc(bug.assignee || 'Не назначен')}</td>
        <td>${planDate(bug.deadline)}${bug.overdue ? '<span class="insight-overdue">(!) Просрочен</span>' : ''}</td>
        </tr>`).join('')}</tbody></table>` : '<p class="empty">Багов не найдено.</p>';
      document.querySelector('#pagination').innerHTML = data.totalPages > 1 ?
        `<button class="btn secondary" id="prev" ${page === 0 ? 'disabled' : ''}>Назад</button>
        <span>Страница ${page + 1} из ${data.totalPages}</span>
        <button class="btn secondary" id="next" ${page + 1 >= data.totalPages ? 'disabled' : ''}>Далее</button>` : '';
      document.querySelector('#prev')?.addEventListener('click', () => load(page - 1));
      document.querySelector('#next')?.addEventListener('click', () => load(page + 1));
    } catch (error) {
      if (ctx.isCurrent() && current === request) { status.textContent = ''; ctx.handleError(error); }
    }
  }
  form.addEventListener('submit', event => { event.preventDefault(); load(0); });
  form.addEventListener('reset', event => {
    event.preventDefault();
    for (const input of form.querySelectorAll('input,select')) {
      if (input.type === 'checkbox') input.checked = false;
      else input.value = '';
    }
    load(0);
  });
  await load(pageNumber(params));
}
