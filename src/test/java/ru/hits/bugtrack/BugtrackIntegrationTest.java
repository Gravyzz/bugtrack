package ru.hits.bugtrack;

import com.fasterxml.jackson.databind.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.servlet.http.Cookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hits.bugtrack.config.DemoData;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.dto.ApiDtos.CreateBugRequest;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.repository.*;
import ru.hits.bugtrack.service.ApiException;
import ru.hits.bugtrack.service.BugService;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"bugtrack.demo.enabled=true", "bugtrack.demo.password=BugtrackDemo2026!"})
@AutoConfigureMockMvc
class BugtrackIntegrationTest {
    static final EmbeddedPostgres POSTGRES;
    static { try { POSTGRES = EmbeddedPostgres.builder().setPort(0).setServerConfig("unix_socket_directories", "").start(); } catch (Exception e) { throw new ExceptionInInitializerError(e); } }

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BugRepository bugs;
    @Autowired HistoryEntryRepository history;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired UserSessionRepository sessions;
    @Autowired ProjectRepository projects;
    @Autowired BugService bugService;
    @Autowired ru.hits.bugtrack.service.ProjectService projectService;
    @Autowired MemberRepository members;
    @Autowired ReleaseRepository releases;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @Test void registersUserAndAllowsLoginWithNormalizedEmail() throws Exception {
        String email = UUID.randomUUID() + "@example.org";
        String password = "Registration2026!";
        var account = Map.of("name", "  Новый пользователь  ",
            "email", email.toUpperCase(Locale.ROOT), "password", password);

        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(account)))
            .andExpect(status().isNoContent());

        var saved = users.findByEmail(email).orElseThrow();
        assertThat(saved.getName()).isEqualTo("Новый пользователь");
        assertThat(saved.getPasswordHash()).isNotEqualTo(password);
        assertThat(passwords.matches(password, saved.getPasswordHash())).isTrue();
        mvc.perform(get("/api/auth/me").cookie(login(email, password).cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value(email));
    }

    @Test void rejectsDuplicateEmailRegardlessOfCase() throws Exception {
        var account = Map.of("name", "Другой Захар", "email", "ZAKHAR@EXAMPLE.ORG",
            "password", "Registration2026!");

        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(account)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.fields.email").exists());
        assertThat(users.findByEmail("zakhar@example.org").orElseThrow().getName()).isEqualTo("Захар");
    }

    @Test void reportsInvalidRegistrationFields() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("name", " ", "email", "invalid", "password", "short"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.name").exists())
            .andExpect(jsonPath("$.fields.email").exists())
            .andExpect(jsonPath("$.fields.password").exists());
    }

    @Test void createsProjectAndAssignsCreatorAsManager() throws Exception {
        Login creator = login("zakhar@example.org");
        String key = "T" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var project = Map.of("key", key, "name", "Новый проект", "description", "Описание",
            "repository", "https://example.org/project");
        String body = json.writeValueAsString(project);

        var response = mvc.perform(post("/api/projects").cookie(creator.cookie()).header("X-CSRF-Token", creator.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.key").value(key))
            .andExpect(jsonPath("$.myRoles[0]").value("MANAGER"))
            .andExpect(jsonPath("$.members.length()").value(1))
            .andExpect(jsonPath("$.members[0].name").value("Захар"))
            .andReturn().getResponse();
        String projectId = json.readTree(response.getContentAsString()).get("id").asText();
        mvc.perform(get("/api/projects/" + projectId).cookie(creator.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.myRoles[0]").value("MANAGER"));
        mvc.perform(post("/api/projects").cookie(creator.cookie()).header("X-CSRF-Token", creator.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.fields.key").exists());
    }

    @Test void managerAddsReleaseAndDuplicateVersionIsRejected() throws Exception {
        Login manager = login("zakhar@example.org");
        String path = "/api/projects/" + DemoData.SHOP_ID + "/releases";
        String version = "test-" + UUID.randomUUID().toString().substring(0, 12);
        String body = json.writeValueAsString(Map.of("version", version, "plannedDate", "2099-06-01"));

        mvc.perform(post(path).cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.version").value(version))
            .andExpect(jsonPath("$.plannedDate").value("2099-06-01"))
            .andExpect(jsonPath("$.released").value(false));
        mvc.perform(get(path).cookie(manager.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.version == '" + version + "')]").isNotEmpty());
        mvc.perform(post(path).cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.fields.version").exists());
    }

    @Test void observerCanReadReleasesButCannotAddOne() throws Exception {
        Login observer = login("observer@example.org");
        String path = "/api/projects/" + DemoData.SHOP_ID + "/releases";
        mvc.perform(get(path).cookie(observer.cookie())).andExpect(status().isOk());
        mvc.perform(post(path).cookie(observer.cookie()).header("X-CSRF-Token", observer.csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("version", "observer-release", "plannedDate", "2099-06-01"))))
            .andExpect(status().isForbidden());
    }

    record Login(Cookie cookie, String csrf) {}
    record WorkFixture(
            UUID projectId,
            UUID managerUserId,
            UUID developerUserId,
            UUID otherUserId,
            UUID reviewerMemberId,
            UUID developerMemberId,
            UUID otherMemberId,
            UUID releaseId
    ) {}

    WorkFixture workFixture() {
        return new TransactionTemplate(transactionManager).execute(tx-> {
            User manager = users.findByEmail("zakhar@example.org").orElseThrow();
            User developer = users.findByEmail("ivan@example.org").orElseThrow();
            User other = users.findByEmail("observer@example.org").orElseThrow();
            String key = "W" + UUID.randomUUID().toString().replace("-", "").substring(0,9).toUpperCase(Locale.ROOT);
            Project project = projects.save(new Project(UUID.randomUUID(), key, "Workflow test", null, null, 1));
            Member reviewer = members.save(new Member(UUID.randomUUID(), manager, project, true, Set.of(Role.MANAGER, Role.TESTER)));
            Member dev = members.save(new Member (UUID.randomUUID(), developer, project, true, Set.of(Role.DEVELOPER)));
            Member second = members.save(new Member(UUID.randomUUID(), other, project, true, Set.of(Role.DEVELOPER)));
            Release release = releases.save(new Release(UUID.randomUUID(), project, "TEST-1", LocalDate.now(ZoneId.of("Europe/Moscow")).plusDays(30)));
            return new WorkFixture(
                    project.getId(),
                    manager.getId(),
                    developer.getId(),
                    other.getId(),
                    reviewer.getId(),
                    dev.getId(),
                    second.getId(),
                    release.getId()
            );
        });
    }

    ConfirmBugRequest workPlan(WorkFixture f, long revision, UUID asigneeId) {
        return new ConfirmBugRequest(
                revision,
                Priority.HIGH,
                f.releaseId(),
                LocalDate.now(ZoneId.of("Europe/Moscow")).plusDays(5),
                "План для проверки workflow",
                f.reviewerMemberId(),
                asigneeId,
                false
        );
    }
    BugView openWorkBug(WorkFixture f, UUID assigneeId) {
        BugView created = bugService.create(
                f.managerUserId(),
                f.projectId(),
                new CreateBugRequest(
                        "Workflow" + UUID.randomUUID(),
                        "Описание",
                        "Шаги",
                        "Ожидаемый результат",
                        "Фактический результат",
                        null,
                        Severity.MAJOR,
                        Priority.HIGH
                )
        );

        return bugService.confirm(
                f.managerUserId(),
                created.id(),
                workPlan(f, created.revision(), assigneeId)
        );
    }

    long activeWorkCount(UUID memberId) {
        return bugs.countByPlan_AssigneeIdAndStatusInAndIdNot(
                memberId,
                List.of(BugStatus.IN_PROGRESS, BugStatus.RETURNED), new UUID(0,0)
        );
    }
    List<Boolean> race(Runnable first, Runnable second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (Runnable action : List.of(first, second)) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Не запущена гонка");
                    }

                    try {
                        action.run();
                        return true;
                    } catch (ApiException exception) {
                        int status = exception.getStatus().value();
                        if (status == 400 || status == 409) {
                            return false;
                        } throw exception;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(
                    results.get(0).get(20, TimeUnit.SECONDS),
                    results.get(1).get(20, TimeUnit.SECONDS)
            );
        } finally {
            start.countDown();
            pool.shutdown();
        }
    }
    Login login(String email) throws Exception {
        return login(email, "BugtrackDemo2026!");
    }

    Login login(String email, String password) throws Exception {
        var response = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(status().isOk()).andReturn().getResponse();
        String raw = response.getHeader("Set-Cookie").split(";",2)[0].split("=",2)[1];
        return new Login(new Cookie("BUGTRACK_SESSION", raw), json.readTree(response.getContentAsString()).get("csrfToken").asText());
    }

    String draft(String title) throws Exception {
        return json.writeValueAsString(Map.of("title",title,"description","Описание ошибки", "steps","1. Открыть страницу", "expected","Страница работает", "actual","Ошибка 500", "severity","CRITICAL", "priority","HIGH"));
    }

    JsonNode create(Login login, String title) throws Exception {
        return json.readTree(mvc.perform(post("/api/projects/"+DemoData.SHOP_ID+"/bugs")
            .cookie(login.cookie()).header("X-CSRF-Token",login.csrf()).contentType(MediaType.APPLICATION_JSON).content(draft(title)))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    @Test void createsBugWithServerAuthorAndHistory() throws Exception {
        Login login=login("zakhar@example.org");
        var bug=create(login,"Не создаётся заказ");
        assertThat(bug.get("status").asText()).isEqualTo("NEW");
        assertThat(bug.get("code").asText()).startsWith("SHOP-");
        assertThat(bug.get("author").asText()).isEqualTo("Захар");
        assertThat(bug.get("reviewer").asText()).isEqualTo("Захар");
        mvc.perform(get("/api/bugs/"+bug.get("id").asText()).cookie(login.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/bugs/"+bug.get("id").asText()+"/history").cookie(login.cookie()))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].action").value("CREATED"));
    }

    @Test void observerCannotCreateEvenWithDirectRequest() throws Exception {
        Login login=login("observer@example.org");long count=bugs.count();
        mvc.perform(post("/api/projects/"+DemoData.SHOP_ID+"/bugs").cookie(login.cookie())
            .header("X-CSRF-Token",login.csrf()).contentType(MediaType.APPLICATION_JSON).content(draft("Попытка")))
            .andExpect(status().isForbidden());
        assertThat(bugs.count()).isEqualTo(count);
    }

    @Test void validatesWhitespaceAndDoesNotWriteHistory() throws Exception {
        Login login=login("zakhar@example.org");long bugCount=bugs.count(),historyCount=history.count();
        mvc.perform(post("/api/projects/"+DemoData.SHOP_ID+"/bugs").cookie(login.cookie())
            .header("X-CSRF-Token",login.csrf()).contentType(MediaType.APPLICATION_JSON).content(draft("   ")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.title").exists());
        assertThat(bugs.count()).isEqualTo(bugCount);assertThat(history.count()).isEqualTo(historyCount);
    }

    @Test void unknownPropertiesCannotSetAuthorOrStatus() throws Exception {
        Login login=login("zakhar@example.org");
        var data=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(draft("Подмена"));data.put("status","CLOSED");
        mvc.perform(post("/api/projects/"+DemoData.SHOP_ID+"/bugs").cookie(login.cookie()).header("X-CSRF-Token",login.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(data.toString())).andExpect(status().isBadRequest());
    }

    @Test void developerCreatesWithoutAssigningThemselfAsReviewer() throws Exception {
        var bug=create(login("ivan@example.org"),"Ошибка разработчика");
        assertThat(bug.get("reviewer").isNull()).isTrue();
    }

    @Test void requiresSessionAndRejectsExpiredSession() throws Exception {
        mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
        Login login=login("zakhar@example.org");
        var u=users.findByEmail("zakhar@example.org").orElseThrow();
        var helper=new ru.hits.bugtrack.service.SessionService(sessions);
        String expiredToken=helper.newToken();
        sessions.save(new UserSession(UUID.randomUUID(),u,helper.hash(expiredToken),"x",Instant.now().minusSeconds(1)));
        mvc.perform(get("/api/projects").cookie(new Cookie("BUGTRACK_SESSION",expiredToken))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/projects").cookie(new Cookie("BUGTRACK_SESSION","invalid"))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(login.cookie())).andExpect(status().isOk());
    }

    @Test void logoutRevokesSession() throws Exception {
        Login login=login("zakhar@example.org");
        mvc.perform(post("/api/auth/logout").cookie(login.cookie()).header("X-CSRF-Token",login.csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(login.cookie())).andExpect(status().isUnauthorized());
    }

    @Test void protectsMutationsFromCsrfAndCrossOrigin() throws Exception {
        Login login=login("zakhar@example.org");
        mvc.perform(post("/api/projects/"+DemoData.SHOP_ID+"/bugs").cookie(login.cookie())
            .contentType(MediaType.APPLICATION_JSON).content(draft("Без токена"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").header("Origin","https://other.example")
            .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test void rejectsWrongPasswordWithoutCreatingSession() throws Exception {
        long count=sessions.count();
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"zakhar@example.org\",\"password\":\"incorrect\"}"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        assertThat(sessions.count()).isEqualTo(count);
    }

    @Test void hidesAnotherProjectsBugsAndHistory() throws Exception {
        Login login=login("zakhar@example.org");
        Project privateProject=projects.save(new Project(UUID.randomUUID(),"PRIVATE","Закрытый проект",null,null,1));
        mvc.perform(get("/api/projects/"+privateProject.getId()+"/bugs").cookie(login.cookie())).andExpect(status().isNotFound());
        var outsider=users.save(new User(UUID.randomUUID(),"Посторонний","outside-"+UUID.randomUUID()+"@example.org","unused"));
        var hash=new ru.hits.bugtrack.service.SessionService(sessions);
        String token=hash.newToken();
        sessions.save(new UserSession(UUID.randomUUID(),outsider,hash.hash(token),"csrf",Instant.now().plusSeconds(600)));
        var bug=create(login,"Недоступный баг");
        Cookie cookie=new Cookie("BUGTRACK_SESSION",token);
        mvc.perform(get("/api/bugs/"+bug.get("id").asText()).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/bugs/"+bug.get("id").asText()+"/history").cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/projects").cookie(cookie)).andExpect(jsonPath("$.length()").value(0));
    }

    @Test void searchesByCodeAndTitleAndCombinesFilters() throws Exception {
        Login login=login("zakhar@example.org");String unique="Проверка-"+UUID.randomUUID();var bug=create(login,unique);
        mvc.perform(get("/api/projects/"+DemoData.SHOP_ID+"/bugs").param("query",bug.get("code").asText()).cookie(login.cookie()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/projects/"+DemoData.SHOP_ID+"/bugs").param("query",unique).param("priority","LOW").cookie(login.cookie()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/projects/"+DemoData.SHOP_ID+"/bugs").param("query",unique).param("status","NEW").param("priority","HIGH").cookie(login.cookie()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }

    @Test void concurrentCreatesAllocateUniqueNumbersAndHistory() throws Exception {
        UUID user=users.findByEmail("zakhar@example.org").orElseThrow().getId();
        long before=history.count();
        var draft=new CreateBugRequest("Параллельный баг","Описание","Шаги","Ожидание","Ошибка",null,Severity.MAJOR,Priority.NORMAL);
        try(var pool=Executors.newFixedThreadPool(4)) {
            List<Callable<String>> calls=new ArrayList<>();
            for(int i=0;i<8;i++)calls.add(()->bugService.create(user,DemoData.SHOP_ID,draft).code());
            var codes=new HashSet<String>();
            for(var result:pool.invokeAll(calls)) codes.add(result.get(15,TimeUnit.SECONDS));
            assertThat(codes).hasSize(8);
        }
        assertThat(history.count()).isEqualTo(before+8);
    }
    @Test
    void workTakeAndRefusePreservePlan() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);
        BugView taken = bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(open.revision()));

        assertThat(taken.status()).isEqualTo(BugStatus.IN_PROGRESS);
        assertThat(taken.assigneeId()).isEqualTo(f.developerMemberId);
        assertThat(taken.revision()).isEqualTo(open.revision() + 1);

        BugView refused = bugService.refuse(
                f.developerUserId(),
                taken.id(),
                new RefuseBugRequest(taken.revision(), "Не успеваю к сроку")
        );
        assertThat(refused.status()).isEqualTo(BugStatus.OPEN);
        assertThat(refused.assigneeId()).isNull();
        assertThat(refused.revision()).isEqualTo(taken.revision() + 1);
        assertThat(refused.targetReleaseId()).isEqualTo(open.targetReleaseId());
        assertThat(refused.deadline()).isEqualTo(open.deadline());
        assertThat(refused.priority()).isEqualTo(open.priority());
        assertThat(refused.reviewerId()).isEqualTo(open.reviewerId());
        assertThat(refused.basis()).isEqualTo(open.basis());
        assertThat(refused.blocksRelease()).isEqualTo(open.blocksRelease());
        assertThat(bugService.history(f.managerUserId(), open.id())).extracting(HistoryView::action).containsExactly("CREATED", "CONFIRMED", "TAKEN", "REFUSED");
    }
    @Test
    void unchangedPlanKeepsRevisionHistoryAndNotifications() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);
        BugView saved = bugService.updatePlan(f.managerUserId(), open.id(), workPlan(f, open.revision(), null));
        assertThat(saved.revision()).isEqualTo(open.revision());
        assertThat(bugService.history(f.managerUserId(), open.id()))
                .extracting(HistoryView::action).containsExactly("CREATED", "CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE bug_id=? AND event='PLAN_UPDATED'",
                Long.class, open.id())).isZero();
    }

    @Test
    void managerCanCorrectPastReleaseDateButMustRespectBugDeadlines() {
        WorkFixture f = workFixture();
        LocalDate yesterday = LocalDate.now(ZoneId.of("Europe/Moscow")).minusDays(1);
        UUID past = newRelease(f, "PAST", yesterday.minusDays(1));
        projectService.updateRelease(f.managerUserId(), f.projectId(), past, yesterday);
        assertThat(releases.findById(past).orElseThrow().getPlannedDate()).isEqualTo(yesterday);
        openWorkBug(f, null);
        assertThatThrownBy(() -> projectService.updateRelease(f.managerUserId(), f.projectId(), f.releaseId(), yesterday))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void workRejectsStaleRevisionWithoutWritingHistory() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);

        bugService.updatePlan(f.managerUserId(), open.id(), workPlan(f, open.revision(), f.developerMemberId()));
        int before = bugService.history(f.managerUserId(), open.id()).size();
        assertThatThrownBy(() -> bugService.take(
                f.developerUserId(),
                open.id(),
                new BugRevisionRequest(open.revision())
        )).isInstanceOfSatisfying(ApiException.class, exception -> assertThat(exception.getStatus().value()).isEqualTo(409));
        assertThat(bugService.history(f.managerUserId(), open.id())).hasSize(before);
    }

    @Test
    void workChecksAssignmentRoleAndIndependentReviewer() {
        WorkFixture f = workFixture();
        BugView assigned = openWorkBug(f, f.developerMemberId());
        assertThatThrownBy(() -> bugService.take(f.otherUserId(), assigned.id(), new BugRevisionRequest(assigned.revision()))).isInstanceOf(ApiException.class);

        assertThatThrownBy(() -> bugService.take(f.managerUserId(), assigned.id(), new BugRevisionRequest(assigned.revision()))).isInstanceOfSatisfying(ApiException.class, exception ->
                assertThat(exception.getStatus().value()).isEqualTo(403));


        jdbc.update("insert into member_roles(member_id, role) values(?, 'DEVELOPER')", f.reviewerMemberId());

        BugView free = openWorkBug(f, null);

        assertThatThrownBy(() -> bugService.take(f.managerUserId(), free.id(), new BugRevisionRequest(
                free.revision()))).isInstanceOfSatisfying(ApiException.class, exception ->
                assertThat(exception.getStatus().value()).isEqualTo(409));
    }

    @Test
    void workInactiveMemberCannotTake() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);


        jdbc.update("update members set active = false where id = ?", f.developerMemberId());

        assertThatThrownBy(() -> bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(open.revision()))).isInstanceOfSatisfying(ApiException.class, exception ->
                assertThat(exception.getStatus().value()).isEqualTo(404));
    }

    @Test
    void workRefuseChecksReasonOwnerAndAllowsManager() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);
        BugView taken = bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(open.revision()));

        assertThatThrownBy(() -> bugService.refuse(
                f.developerUserId(), taken.id(), new RefuseBugRequest(taken.revision(), "   ")
        )).isInstanceOf(ApiException.class);

        assertThatThrownBy(() -> bugService.refuse(
                f.otherUserId(), taken.id(), new RefuseBugRequest(taken.revision(), "Чужая задача")
        )).isInstanceOfSatisfying(ApiException.class, exception ->
                assertThat(exception.getStatus().value()).isEqualTo(403));

        BugView result = bugService.refuse(
                f.managerUserId(), taken.id(), new RefuseBugRequest(taken.revision(), "Освобождаю назначение")
        );

        assertThat(result.status()).isEqualTo(BugStatus.OPEN);
        assertThat(result.assigneeId()).isNull();
    }

    @Test
    void workReturnedCountsTowardLimitButCanResume() {
        WorkFixture f = workFixture();
        List<BugView> taken = new ArrayList<>();

        for (int i = 0; i<3;i++) {
            BugView open = openWorkBug(f, null);
            taken.add(bugService.take(
                    f.developerUserId(), open.id(), new BugRevisionRequest(open.revision())
            ));
        }
        BugView returned = taken.getFirst();


        jdbc.update("update bugs set status = 'RETURNED', revision = revision + 1 where id = ?", returned.id());


        BugView fourth = openWorkBug(f, null);

        assertThat(activeWorkCount(f.developerMemberId())).isEqualTo(3);

        assertThatThrownBy(() -> bugService.take(
                f.developerUserId(), fourth.id(), new BugRevisionRequest(fourth.revision())
        )).isInstanceOfSatisfying(ApiException.class, exception ->
                assertThat(exception.getStatus().value()).isEqualTo(409));

        BugView fresh = bugService.get(f.developerUserId(), returned.id());

        assertThatThrownBy(() -> bugService.resume(
                f.otherUserId(), fresh.id(), new BugRevisionRequest(fresh.revision())
        )).isInstanceOf(ApiException.class);

        BugView resumed = bugService.resume(
                f.developerUserId(), fresh.id(), new BugRevisionRequest(fresh.revision())
        );

        assertThat(resumed.status()).isEqualTo(BugStatus.IN_PROGRESS);

        assertThat(resumed.assigneeId()).isEqualTo(f.developerMemberId());
        assertThat(activeWorkCount(f.developerMemberId())).isEqualTo(3);

        assertThatThrownBy(() -> bugService.resume(
                f.developerUserId(), resumed.id(), new BugRevisionRequest(resumed.revision())
        )).isInstanceOf(ApiException.class);
    }

    @Test
    void workOnlyOneDeveloperCanTakeSameBug() throws Exception {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);

        List<Boolean> results = race(
                () -> bugService.take(
                        f.developerUserId(), open.id(),
                        new BugRevisionRequest(open.revision())),
                () -> bugService.take(
                        f.otherUserId(), open.id(),
                        new BugRevisionRequest(open.revision()))
        );

        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(bugService.get(f.managerUserId(), open.id()).status()).isEqualTo(BugStatus.IN_PROGRESS);
    }

    @Test
    void workConcurrentTakesCannotExceedLimit() throws Exception {
        WorkFixture f = workFixture();

        for (int i = 0;i<2;i++) {
            BugView open = openWorkBug(f, null);
            bugService.take(
                    f.developerUserId(), open.id(), new BugRevisionRequest(open.revision())
            );
        }

        BugView first = openWorkBug(f, null);
        BugView second = openWorkBug(f, null);

        List<Boolean> results = race(
                () -> bugService.take(
                        f.developerUserId(), first.id(),
                        new BugRevisionRequest(first.revision())),
                () -> bugService.take(
                        f.developerUserId(), second.id(),
                        new BugRevisionRequest(second.revision()))
        );

        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(activeWorkCount(f.developerMemberId())).isEqualTo(3);
    }

    @Test
    void workTakeAndReassignmentShareRecipientLock() throws Exception {
        WorkFixture f = workFixture();

        for (int i = 0;i<2;i++) {
            BugView open = openWorkBug(f, null);
            bugService.take(
                    f.developerUserId(), open.id(), new BugRevisionRequest(open.revision())
            );
        }

        BugView candidate = openWorkBug(f, null);
        BugView otherOpen = openWorkBug(f, f.otherMemberId());

        BugView otherActive = bugService.take(
                f.otherUserId(), otherOpen.id(), new BugRevisionRequest(otherOpen.revision())
        );

        List<Boolean> results = race(
                () -> bugService.take(
                        f.developerUserId(), candidate.id(),
                        new BugRevisionRequest(candidate.revision())),
                () -> bugService.updatePlan(
                        f.managerUserId(), otherActive.id(),
                        workPlan(f, otherActive.revision(), f.developerMemberId()))
        );

        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(activeWorkCount(f.developerMemberId())).isEqualTo(3);
    }

    @Test
    void workEndpointsValidateRequestsAndReturnUpdateCard() throws Exception {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, null);
        Login developer = login("ivan@example.org");

        String path = "/api/bugs/" + open.id();

        mvc.perform(post(path + "/take")
                .cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());

        var takenResponse = mvc.perform(post(path + "/take")
                .cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new BugRevisionRequest(open.revision())))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS")).andReturn().getResponse();

        long revision = json.readTree(takenResponse.getContentAsString()).get("revision").asLong();

        mvc.perform(post(path+"/refuse")
                .cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new RefuseBugRequest(revision, "   ")))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.reason").exists());

        mvc.perform(post(path + "/refuse")
                .cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new RefuseBugRequest(revision, "Нет времени")))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"));

        BugView againOpen = bugService.get(f.developerUserId(), open.id());
        BugView againTaken = bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(againOpen.revision()));

        jdbc.update("update bugs set status = 'RETURNED', revision = revision + 1 where id = ?", againTaken.id());

        BugView returned = bugService.get(f.developerUserId(), open.id());

        mvc.perform(post(path + "/resume")
                .cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new BugRevisionRequest(returned.revision())))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
    }

    @Test void publishesReleaseAndMovesOnlyItsUnfinishedBugs() throws Exception {
        WorkFixture fixture = workFixture();
        BugView pending = openWorkBug(fixture, null);
        BugView finished = openWorkBug(fixture, null);
        markClosed(finished.id(), fixture.releaseId());
        UUID next = newRelease(fixture, "TEST-2", pending.deadline().minusDays(1));

        Login manager = login("zakhar@example.org");
        String path = "/api/projects/" + fixture.projectId() + "/releases/" + fixture.releaseId();
        mvc.perform(get(path + "/preview").cookie(manager.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.remaining.length()").value(1))
            .andExpect(jsonPath("$.remaining[0].id").value(pending.id().toString()));

        mvc.perform(post(path + "/publish").cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(new PublishReleaseRequest(next, Map.of()))))
            .andExpect(status().isConflict());
        assertThat(releases.findById(fixture.releaseId()).orElseThrow().isReleased()).isFalse();

        mvc.perform(post(path + "/publish").cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(new PublishReleaseRequest(next, Map.of(pending.id(), pending.revision())))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.released").value(true));
        var moved = bugService.get(fixture.managerUserId(), pending.id());
        assertThat(moved.targetReleaseId()).isEqualTo(next);
        assertThat(moved.deadline()).isEqualTo(pending.deadline().minusDays(1));
        assertThat(bugService.get(fixture.managerUserId(), finished.id()).targetReleaseId()).isEqualTo(fixture.releaseId());
        assertThat(bugService.history(fixture.managerUserId(), pending.id()))
            .anyMatch(entry -> entry.action().equals("RELEASE_MOVED"));
    }

    @Test void reopensBeforeReleaseAndReportsRecurrenceAfterRelease() throws Exception {
        WorkFixture fixture = workFixture();
        BugView toReopen = openWorkBug(fixture, fixture.developerMemberId());
        markClosed(toReopen.id(), fixture.releaseId());
        BugView reopened = bugService.reopen(fixture.managerUserId(), toReopen.id(),
            new RepeatBugRequest(toReopen.revision(), "Проверка снова не проходит"));
        assertThat(reopened.status()).isEqualTo(BugStatus.OPEN);
        assertThat(reopened.assigneeId()).isEqualTo(fixture.developerMemberId());
        assertThat(reopened.reopenCount()).isOne();
        assertThat(reopened.fixedReleaseVersion()).isNull();

        markClosed(reopened.id(), fixture.releaseId());
        jdbc.update("update releases set released_at = now() where id = ?", fixture.releaseId());
        var reason = new RepeatBugRequest(reopened.revision(), "Воспроизводится после выпуска");
        assertThatThrownBy(() -> bugService.reopen(fixture.managerUserId(), reopened.id(), reason))
            .isInstanceOf(ApiException.class);
        BugView report = bugService.reportRecurrence(fixture.developerUserId(), reopened.id(), reason);
        assertThat(report.status()).isEqualTo(BugStatus.NEW);
        assertThat(report.relatedBugId()).isEqualTo(reopened.id());
    }

    @Test void restoresRejectedBugWithNewPlanAndKeepsPreviousDecisionInHistory() {
        WorkFixture fixture = workFixture();
        BugView original = openWorkBug(fixture, null);
        BugView newBug = bugService.create(fixture.managerUserId(), fixture.projectId(),
            new CreateBugRequest("Дубликат", "Описание", "Шаги", "Ожидание", "Факт", null, Severity.MAJOR, Priority.HIGH));
        BugView rejected = bugService.reject(fixture.managerUserId(), newBug.id(),
            new RejectBugRequest(newBug.revision(), Resolution.DUPLICATE, "Первичное решение", original.code()));
        BugView restored = bugService.restore(fixture.managerUserId(), rejected.id(),
            new RestoreBugRequest(workPlan(fixture, rejected.revision(), null), "Дубликат отличался"));
        assertThat(restored.status()).isEqualTo(BugStatus.OPEN);
        assertThat(restored.resolution()).isNull();
        assertThat(restored.relatedBugId()).isNull();
        assertThat(bugService.history(fixture.managerUserId(), restored.id()))
            .anyMatch(entry -> entry.action().equals("RESTORED") && entry.before().contains(original.code()));
    }

    private UUID newRelease(WorkFixture fixture, String version, LocalDate plannedDate) {
        return new TransactionTemplate(transactionManager).execute(transaction ->
            releases.save(new Release(UUID.randomUUID(), projects.getReferenceById(fixture.projectId()),
                version, plannedDate)).getId());
    }

    private void markClosed(UUID bugId, UUID releaseId) {
        jdbc.update("update bugs set status = 'CLOSED', resolution = 'FIXED', fixed_release_id = ? where id = ?", releaseId, bugId);
    }

    @Test void createsBugWithAttachmentAndOnlyLetsProjectMembersDownload() throws Exception {
        Login manager = login("zakhar@example.org");
        var fields = new MockMultipartFile("data", "", "application/json",
            draft("Баг с вложением").getBytes(StandardCharsets.UTF_8));
        byte[] payload = "Диагностика".getBytes(StandardCharsets.UTF_8);
        var file = new MockMultipartFile("files", "report.log", "text/plain", payload);
        String path = "/api/projects/" + DemoData.SHOP_ID + "/bugs/with-attachments";

        var response = mvc.perform(multipart(path).file(fields).file(file)
            .cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf()))
            .andExpect(status().isCreated()).andReturn().getResponse();
        String bugId = json.readTree(response.getContentAsString()).get("id").asText();
        String attachments = "/api/bugs/" + bugId + "/attachments";

        Login observer = login("observer@example.org");
        var listed = mvc.perform(get(attachments).cookie(observer.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].filename").value("report.log")).andReturn().getResponse();
        String attachmentId = json.readTree(listed.getContentAsString()).get(0).get("id").asText();
        mvc.perform(get(attachments + "/" + attachmentId).cookie(observer.cookie()))
            .andExpect(status().isOk()).andExpect(header().string("Content-Disposition",
                org.hamcrest.Matchers.startsWith("attachment"))).andExpect(content().bytes(payload));

        BugView privateBug = openWorkBug(workFixture(), null);
        mvc.perform(get("/api/bugs/" + privateBug.id() + "/attachments/" + attachmentId).cookie(observer.cookie()))
            .andExpect(status().isNotFound());
        mvc.perform(get(attachments + "/" + attachmentId))
            .andExpect(status().isUnauthorized());

        String outsiderEmail = UUID.randomUUID() + "@example.org";
        String outsiderPassword = "Outsider2026!";
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(new RegisterRequest("Внешний пользователь", outsiderEmail, outsiderPassword))))
            .andExpect(status().isNoContent());
        Login outsider = login(outsiderEmail, outsiderPassword);
        mvc.perform(get(attachments + "/" + attachmentId).cookie(outsider.cookie()))
            .andExpect(status().isNotFound());
    }

    @Test void rejectsInvalidAttachmentWithoutSavingBug() throws Exception {
        Login manager = login("zakhar@example.org");
        long before = bugs.count();
        var fields = new MockMultipartFile("data", "", "application/json",
            draft("Баг с неверным файлом").getBytes(StandardCharsets.UTF_8));
        var invalid = new MockMultipartFile("files", "not-an-image.png", "image/png",
            "Обычный текст".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/projects/" + DemoData.SHOP_ID + "/bugs/with-attachments").file(fields).file(invalid)
            .cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.files").exists());
        assertThat(bugs.count()).isEqualTo(before);
    }

    @Test void observesAndCommentsButCannotEditBugDescription() throws Exception {
        Login author = login("ivan@example.org");
        Login observer = login("observer@example.org");
        var bug = create(author, "Баг для обсуждения");
        String path = "/api/bugs/" + bug.get("id").asText();
        String edit = json.writeValueAsString(new EditBugDescriptionRequest(bug.get("revision").asLong(), "Новое описание"));

        mvc.perform(patch(path + "/description").cookie(observer.cookie()).header("X-CSRF-Token", observer.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(edit)).andExpect(status().isForbidden());
        mvc.perform(patch(path + "/description").cookie(author.cookie()).header("X-CSRF-Token", author.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(edit))
            .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("Новое описание"));
        mvc.perform(patch(path + "/description").cookie(author.cookie()).header("X-CSRF-Token", author.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(edit)).andExpect(status().isConflict());
        mvc.perform(post(path + "/comments").cookie(observer.cookie()).header("X-CSRF-Token", observer.csrf())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new AddBugCommentRequest("Нашёл пример"))))
            .andExpect(status().isNoContent());
        mvc.perform(get(path + "/history").cookie(author.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.action == 'DESCRIPTION_EDITED' && @.after == 'Новое описание')]").isNotEmpty())
            .andExpect(jsonPath("$[?(@.action == 'COMMENT_ADDED' && @.comment == 'Нашёл пример')]").isNotEmpty());
    }

    BugView workingBug(WorkFixture f) {
        BugView open = openWorkBug(f, null);
        return bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(open.revision()));
    }

    SubmitFixRequest fixData(BugView bug, UUID releaseId) {
        return new SubmitFixRequest(bug.revision(), releaseId, "Исправлена проверка данных",
                List.of("https://github.com/Gravyzz/bugtrack/commit/abc123"));
    }

    long fixCount(UUID bugId) {
        return jdbc.queryForObject("select count(*) from fixes where bug_id = ?", Long.class, bugId);
    }

    @Test void submitsFixThroughHttpAndSavesHistoryAndNotification() throws Exception {
        WorkFixture f = workFixture();
        BugView before = workingBug(f);
        Login developer = login("ivan@example.org");
        mvc.perform(post("/api/bugs/" + before.id() + "/submit")
                .cookie(developer.cookie()).header("X-CSRF-Token", developer.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(fixData(before, f.releaseId()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_REVIEW"))
                .andExpect(jsonPath("$.revision").value(before.revision() + 1));
        BugView after = bugService.get(f.developerUserId(), before.id());
        assertThat(after.targetReleaseId()).isEqualTo(before.targetReleaseId());
        assertThat(after.deadline()).isEqualTo(before.deadline());
        assertThat(after.assigneeId()).isEqualTo(before.assigneeId());
        assertThat(activeWorkCount(f.developerMemberId())).isZero();
        assertThat(bugService.fixes(f.managerUserId(), before.id())).singleElement().satisfies(fix -> {
            assertThat(fix.ordinal()).isEqualTo(1);
            assertThat(fix.releaseId()).isEqualTo(f.releaseId());
            assertThat(fix.accepted()).isNull();
            assertThat(fix.links()).hasSize(1);
        });
        mvc.perform(get("/api/bugs/" + before.id() + "/fixes").cookie(developer.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].ordinal").value(1));
        assertThat(jdbc.queryForObject("select count(*) from history_entries where bug_id=? and action='FIX_SUBMITTED'", Long.class, before.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from notifications where bug_id=? and recipient_id=? and event='FIX_SUBMITTED'", Long.class, before.id(), f.reviewerMemberId())).isEqualTo(1);
    }

    @Test void submitRejectsBadFieldsWithoutPartialWrites() {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        List<SubmitFixRequest> invalid = List.of(
                new SubmitFixRequest(bug.revision(), f.releaseId(), " ", List.of("https://example.org/commit/1")),
                new SubmitFixRequest(bug.revision(), f.releaseId(), "x".repeat(5001), List.of("https://example.org/commit/1")),
                new SubmitFixRequest(bug.revision(), f.releaseId(), "Fix", List.of()),
                new SubmitFixRequest(bug.revision(), f.releaseId(), "Fix", List.of("http://example.org/commit/1")),
                new SubmitFixRequest(bug.revision(), f.releaseId(), "Fix", Collections.nCopies(21, "https://example.org/commit/1")),
                new SubmitFixRequest(bug.revision(), null, "Fix", List.of("https://example.org/commit/1")));
        for (SubmitFixRequest request : invalid) {
            assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), request))
                    .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(400));
        }
        assertThat(fixCount(bug.id())).isZero();
        assertThat(bugService.get(f.developerUserId(), bug.id()).revision()).isEqualTo(bug.revision());
        assertThat(jdbc.queryForObject("select count(*) from notifications where bug_id=? and event='FIX_SUBMITTED'", Long.class, bug.id())).isZero();
    }

    @Test void submitRejectsWrongActorAndReturnedStatus() {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        for (UUID actor : List.of(f.managerUserId(), f.otherUserId())) {
            assertThatThrownBy(() -> bugService.submit(actor, bug.id(), fixData(bug, f.releaseId())))
                    .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(403));
        }
        jdbc.update("update bugs set status='RETURNED', revision=revision+1 where id=?", bug.id());
        BugView returned = bugService.get(f.developerUserId(), bug.id());
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), fixData(returned, f.releaseId())))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(409));
        assertThat(fixCount(bug.id())).isZero();
    }

    @Test void submitRejectsForeignAndPublishedReleases() {
        WorkFixture f = workFixture();
        WorkFixture other = workFixture();
        BugView bug = workingBug(f);
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), fixData(bug, other.releaseId())))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(400));
        jdbc.update("update releases set released_at=current_timestamp where id=?", f.releaseId());
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), fixData(bug, f.releaseId())))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(400));
        assertThat(fixCount(bug.id())).isZero();
    }

    @Test void submitRejectsInactiveAndDependentReviewer() {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        jdbc.update("update members set active=false where id=?", f.reviewerMemberId());
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), fixData(bug, f.releaseId())))
                .isInstanceOf(ApiException.class);
        jdbc.update("insert into member_roles(member_id,role) values (?, 'TESTER')", f.developerMemberId());
        jdbc.update("update bugs set reviewer_id=? where id=?", f.developerMemberId(), bug.id());
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), fixData(bug, f.releaseId())))
                .isInstanceOf(ApiException.class);
        assertThat(fixCount(bug.id())).isZero();
    }

    @Test void simultaneousSubmissionsCreateOneAttempt() throws Exception {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        Runnable submit = () -> bugService.submit(f.developerUserId(), bug.id(), fixData(bug, f.releaseId()));
        assertThat(race(submit, submit)).containsExactlyInAnyOrder(true, false);
        assertThat(fixCount(bug.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from notifications where bug_id=? and event='FIX_SUBMITTED'", Long.class, bug.id())).isEqualTo(1);
    }

    @Test void newAttemptPreservesPreviousPayload() {
        WorkFixture f = workFixture();
        BugView first = workingBug(f);
        bugService.submit(f.developerUserId(), first.id(), fixData(first, f.releaseId()));
        // Test fixture only: the real review command belongs to the next task.
        jdbc.update("update fixes set accepted=false where bug_id=?", first.id());
        jdbc.update("update bugs set status='RETURNED', revision=revision+1 where id=?", first.id());
        BugView returned = bugService.get(f.developerUserId(), first.id());
        BugView resumed = bugService.resume(f.developerUserId(), first.id(), new BugRevisionRequest(returned.revision()));
        bugService.submit(f.developerUserId(), first.id(), new SubmitFixRequest(resumed.revision(), f.releaseId(), "Вторая попытка",
                List.of("https://example.org/commit/second")));
        var fixes = bugService.fixes(f.developerUserId(), first.id());
        assertThat(fixes).hasSize(2);
        assertThat(fixes.get(0).ordinal()).isEqualTo(2);
        assertThat(fixes.get(1).description()).isEqualTo("Исправлена проверка данных");
        assertThat(fixes.get(1).links()).containsExactly("https://github.com/Gravyzz/bugtrack/commit/abc123");
    }

    @Test void fixReleaseIsIndependentOfTargetAndCanBeReadAfterPublication() {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        UUID fixRelease = UUID.randomUUID();
        jdbc.update("insert into releases(id,project_id,version,planned_date) values (?,?,?,?)",
                fixRelease, f.projectId(), "FIX-2", LocalDate.now().plusDays(40));
        bugService.submit(f.developerUserId(), bug.id(), fixData(bug, fixRelease));
        jdbc.update("update releases set released_at=current_timestamp where id=?", fixRelease);
        assertThat(bugService.get(f.developerUserId(), bug.id()).targetReleaseId()).isEqualTo(f.releaseId());
        assertThat(bugService.fixes(f.managerUserId(), bug.id()).getFirst().releaseId()).isEqualTo(fixRelease);
        jdbc.update("update members set active=false where id=?", f.developerMemberId());
        assertThatThrownBy(() -> bugService.fixes(f.developerUserId(), bug.id())).isInstanceOf(ApiException.class);
    }

    @Test void submitRejectsStaleRevision() {
        WorkFixture f = workFixture();
        BugView bug = workingBug(f);
        SubmitFixRequest stale = new SubmitFixRequest(bug.revision() - 1, f.releaseId(),
                "Fix", List.of("https://example.org/commit/1"));
        assertThatThrownBy(() -> bugService.submit(f.developerUserId(), bug.id(), stale))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus().value()).isEqualTo(409));
        assertThat(fixCount(bug.id())).isZero();
        assertThat(bugService.get(f.developerUserId(), bug.id()).status()).isEqualTo(BugStatus.IN_PROGRESS);
    }

    @Autowired ru.hits.bugtrack.service.TeamService teamService;

    ru.hits.bugtrack.dto.TeamDtos.TeamMemberView teamMember(WorkFixture f, UUID memberId) {
        return teamService.list(f.managerUserId(), f.projectId()).stream()
                .filter(m -> m.id().equals(memberId)).findFirst().orElseThrow();
    }

    ru.hits.bugtrack.dto.TeamDtos.RemoveMemberRequest removal(
            long revision, Map<UUID, UUID> replacements) {
        return new ru.hits.bugtrack.dto.TeamDtos.RemoveMemberRequest(
                revision, "Больше не участвует", replacements);
    }

    @Test
    void invitationJoinsNewMemberAndDoesNotEscalateExistingMember() {
        WorkFixture f = workFixture();
        User newcomer = users.save(new User(UUID.randomUUID(), "Новый участник",
                UUID.randomUUID() + "@example.org", "unused"));
        var invite = teamService.invite(f.managerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.DEVELOPER)));
        assertThat(teamService.preview(invite.token()).projectId()).isEqualTo(f.projectId());
        assertThat(teamService.join(newcomer.getId(), invite.token())).isEqualTo(f.projectId());
        Member joined = members.findByUserIdAndProjectId(newcomer.getId(), f.projectId()).orElseThrow();
        assertThat(joined.getRoles()).containsExactly(Role.DEVELOPER);
        var managerInvite = teamService.invite(f.managerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.MANAGER)));
        teamService.join(newcomer.getId(), managerInvite.token());
        assertThat(members.findById(joined.getId()).orElseThrow().getRoles())
                .containsExactly(Role.DEVELOPER);
    }

    @Test
    void revokedAndExpiredInvitationsCannotReactivateMember() {
        WorkFixture f = workFixture();
        teamService.remove(f.managerUserId(), f.projectId(), f.otherMemberId(), removal(teamMember(f, f.otherMemberId()).revision(), Map.of()));
        var revoked = teamService.invite(f.managerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.DEVELOPER)));
        teamService.revoke(f.managerUserId(), f.projectId(), revoked.id());
        assertThatThrownBy(() -> teamService.join(f.otherUserId(), revoked.token()))
                .isInstanceOf(ApiException.class);
        var expired = teamService.invite(f.managerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.TESTER)));
        jdbc.update("update invitations set created_at = now() - interval '8 days', expires_at = now() - interval '1 day' where id = ?",
                expired.id());
        assertThatThrownBy(() -> teamService.join(f.otherUserId(), expired.token()))
                .isInstanceOf(ApiException.class);
        assertThat(members.findById(f.otherMemberId()).orElseThrow().isActive()).isFalse();
    }

    @Test
    void reactivationReusesMembershipAndInvitationRoles() {
        WorkFixture f = workFixture();
        teamService.remove(f.managerUserId(), f.projectId(), f.otherMemberId(), removal(teamMember(f, f.otherMemberId()).revision(), Map.of()));
        var invite = teamService.invite(f.managerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.TESTER)));
        teamService.join(f.otherUserId(), invite.token());
        Member restored = members.findByUserIdAndProjectId(f.otherUserId(), f.projectId()).orElseThrow();
        assertThat(restored.getId()).isEqualTo(f.otherMemberId());
        assertThat(restored.isActive()).isTrue();
        assertThat(restored.getRoles()).containsExactly(Role.TESTER);
    }

    @Test
    void lastManagerCannotBeRemovedOrDemoted() {
        WorkFixture f = workFixture();
        assertThatThrownBy(() -> teamService.remove(f.managerUserId(), f.projectId(),
                f.reviewerMemberId(), removal(teamMember(f, f.reviewerMemberId()).revision(), Map.of()))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> teamService.changeRoles(f.managerUserId(), f.projectId(),
                f.reviewerMemberId(), new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(
                        teamMember(f, f.reviewerMemberId()).revision(), Set.of(Role.TESTER), Map.of()))).isInstanceOf(ApiException.class);
        assertThat(teamMember(f, f.reviewerMemberId()).roles()).contains(Role.MANAGER);
    }

    @Test
    void removingAssigneeInterruptsReviewButPreservesAttemptAndPlan() {
        WorkFixture f = workFixture();
        BugView open = openWorkBug(f, f.developerMemberId());
        BugView working = bugService.take(f.developerUserId(), open.id(), new BugRevisionRequest(open.revision()));
        BugView review = bugService.submit(f.developerUserId(), working.id(), fixData(working, f.releaseId()));
        var attemptsBefore = bugService.fixes(f.managerUserId(), review.id());
        teamService.remove(f.managerUserId(), f.projectId(), f.developerMemberId(), removal(teamMember(f, f.developerMemberId()).revision(), Map.of()));
        BugView result = bugService.get(f.managerUserId(), review.id());
        assertThat(result.status()).isEqualTo(BugStatus.OPEN);
        assertThat(result.assigneeId()).isNull();
        assertThat(result.targetReleaseId()).isEqualTo(review.targetReleaseId());
        assertThat(result.deadline()).isEqualTo(review.deadline());
        assertThat(result.revision()).isGreaterThan(review.revision());
        assertThat(bugService.fixes(f.managerUserId(), review.id())).isEqualTo(attemptsBefore);
        assertThat(bugService.history(f.managerUserId(), review.id()))
                .anySatisfy(h -> assertThat(h.comment()).contains("прервана"));
        assertThatThrownBy(() -> bugService.get(f.developerUserId(), review.id())).isInstanceOf(ApiException.class);
    }

    @Test
    void reviewerTransferRejectsOwnAssigneeAndRollsBackThenAcceptsIndependentReplacement() {
        WorkFixture f = workFixture();
        teamService.changeRoles(f.managerUserId(), f.projectId(), f.otherMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(teamMember(f, f.otherMemberId()).revision(), Set.of(Role.MANAGER), Map.of()));
        BugView bug = openWorkBug(f, f.developerMemberId());
        teamService.changeRoles(f.managerUserId(), f.projectId(), f.developerMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(teamMember(f, f.developerMemberId()).revision(),
                        Set.of(Role.DEVELOPER, Role.TESTER), Map.of()));
        long beforeHistory = history.count();
        assertThatThrownBy(() -> teamService.remove(f.otherUserId(), f.projectId(),
                f.reviewerMemberId(), removal(teamMember(f, f.reviewerMemberId()).revision(), Map.of(bug.id(), f.developerMemberId()))))
                .isInstanceOf(ApiException.class);
        assertThat(history.count()).isEqualTo(beforeHistory);
        assertThat(members.findById(f.reviewerMemberId()).orElseThrow().isActive()).isTrue();
        teamService.remove(f.otherUserId(), f.projectId(), f.reviewerMemberId(),
                removal(teamMember(f, f.reviewerMemberId()).revision(), Map.of(bug.id(), f.otherMemberId())));
        BugView after = bugService.get(f.otherUserId(), bug.id());
        assertThat(after.reviewerId()).isEqualTo(f.otherMemberId());
        assertThat(after.author()).isEqualTo(bug.author());
        assertThat(after.assigneeId()).isEqualTo(f.developerMemberId());
    }

    @Test
    void removingDeveloperRoleRequiresReassignmentAndStaleMembershipVersionFails() {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        bugService.take(f.developerUserId(), bug.id(), new BugRevisionRequest(bug.revision()));
        long originalRevision = teamMember(f, f.developerMemberId()).revision();
        assertThatThrownBy(() -> teamService.changeRoles(f.managerUserId(), f.projectId(), f.developerMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(originalRevision, Set.of(Role.TESTER), Map.of())))
                .isInstanceOf(ApiException.class);
        var current = bugService.get(f.managerUserId(), bug.id());
        assertThat(current.assigneeId()).isEqualTo(f.developerMemberId());
        bugService.updatePlan(f.managerUserId(), bug.id(), workPlan(f, current.revision(), f.otherMemberId()));
        var changed = teamService.changeRoles(f.managerUserId(), f.projectId(), f.developerMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(originalRevision, Set.of(Role.TESTER), Map.of()));
        assertThat(changed.revision()).isGreaterThan(originalRevision);
        assertThatThrownBy(() -> teamService.changeRoles(f.managerUserId(), f.projectId(), f.developerMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(originalRevision, Set.of(Role.DEVELOPER), Map.of())))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void developerCannotManageInvitesOrRoles() {
        WorkFixture f = workFixture();
        assertThatThrownBy(() -> teamService.invite(f.developerUserId(), f.projectId(),
                new ru.hits.bugtrack.dto.TeamDtos.InviteRequest(Set.of(Role.MANAGER))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> teamService.remove(f.developerUserId(), f.projectId(),
                f.otherMemberId(), removal(teamMember(f, f.otherMemberId()).revision(), Map.of()))).isInstanceOf(ApiException.class);
    }

    @Test
    void concurrentDemotionsCannotRemoveBothManagers() throws Exception {
        WorkFixture f = workFixture();
        var second = teamService.changeRoles(f.managerUserId(), f.projectId(), f.otherMemberId(),
                new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(teamMember(f, f.otherMemberId()).revision(), Set.of(Role.MANAGER), Map.of()));
        long firstRevision = teamMember(f, f.reviewerMemberId()).revision();
        assertThat(race(
                () -> teamService.changeRoles(f.managerUserId(), f.projectId(), f.reviewerMemberId(),
                        new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(firstRevision, Set.of(Role.TESTER), Map.of())),
                () -> teamService.changeRoles(f.otherUserId(), f.projectId(), f.otherMemberId(),
                        new ru.hits.bugtrack.dto.TeamDtos.ChangeMemberRequest(second.revision(), Set.of(Role.TESTER), Map.of()))
        )).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void takingBugConcurrentlyWithExclusionCannotLeaveExcludedAssignee() throws Exception {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        long memberRevision = teamMember(f, f.developerMemberId()).revision();
        race(() -> {
                try {
                    bugService.take(f.developerUserId(), bug.id(), new BugRevisionRequest(bug.revision()));
                } catch (ApiException ex) {
                    if (ex.getStatus().value() != 404) throw ex;
                }
             },
             () -> teamService.remove(f.managerUserId(), f.projectId(), f.developerMemberId(), removal(memberRevision, Map.of())));
        assertThat(members.findById(f.developerMemberId()).orElseThrow().isActive()).isFalse();
        BugView after = bugService.get(f.managerUserId(), bug.id());
        assertThat(after.status()).isEqualTo(BugStatus.OPEN);
        assertThat(after.assigneeId()).isNull();
    }

    @Test
    void invitationHttpRequiresSessionCsrfAndManager() throws Exception {
        WorkFixture f = workFixture();
        String url = "/api/projects/" + f.projectId() + "/invitations";
        Login manager = login("zakhar@example.org");
        Login dev = login("ivan@example.org");
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                .content("{\"roles\":[\"DEVELOPER\"]}")).andExpect(status().isUnauthorized());
        mvc.perform(post(url).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"roles\":[\"DEVELOPER\"]}")).andExpect(status().isForbidden());
        mvc.perform(post(url).cookie(dev.cookie()).header("X-CSRF-Token", dev.csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"DEVELOPER\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).cookie(manager.cookie()).header("X-CSRF-Token", manager.csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"DEVELOPER\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").isString());
    }

    @Autowired ru.hits.bugtrack.service.NotificationService notificationService;
    @Autowired ru.hits.bugtrack.service.InsightService insightService;
    @Autowired ru.hits.bugtrack.service.BugReminderWorker reminderWorker;

    @Test
    void notificationsAreDeduplicatedAndPlanReassignmentNotifiesBoth() {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE bug_id=? AND event='CREATED'", Long.class, bug.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT recipient_id FROM notifications WHERE bug_id=? AND event='CONFIRMED'", UUID.class, bug.id())).isEqualTo(f.developerMemberId());
        bugService.updatePlan(f.managerUserId(), bug.id(), workPlan(f, bug.revision(), f.otherMemberId()));
        assertThat(jdbc.queryForList("SELECT recipient_id FROM notifications WHERE bug_id=? AND event='PLAN_UPDATED'", UUID.class, bug.id()))
                .containsExactlyInAnyOrder(f.developerMemberId(), f.otherMemberId());
    }

    @Test
    void confirmationWithoutAssigneeNotifiesActiveDevelopers() {
        WorkFixture f = workFixture();
        jdbc.update("UPDATE members SET active=false WHERE id=?", f.otherMemberId());
        BugView bug = openWorkBug(f, null);
        assertThat(jdbc.queryForList("SELECT recipient_id FROM notifications WHERE bug_id=? AND event='CONFIRMED'", UUID.class, bug.id()))
                .containsExactly(f.developerMemberId());
    }

    @Test
    void failedActionDoesNotCreateNotifications() {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        long before = jdbc.queryForObject("SELECT count(*) FROM notifications WHERE bug_id=?", Long.class, bug.id());
        assertThatThrownBy(() -> bugService.take(f.developerUserId(), bug.id(), new BugRevisionRequest(bug.revision() + 1)))
                .isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE bug_id=?", Long.class, bug.id())).isEqualTo(before);
    }

    @Test
    void notificationOwnershipAndRevokedAccessAreChecked() throws Exception {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        UUID notification = jdbc.queryForObject("SELECT id FROM notifications WHERE bug_id=? AND event='CONFIRMED'", UUID.class, bug.id());
        Login other = login("observer@example.org");
        mvc.perform(post("/api/notifications/" + notification + "/open").cookie(other.cookie())
                .header("X-CSRF-Token", other.csrf())).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT is_read FROM notifications WHERE id=?", Boolean.class, notification)).isFalse();
        Login developer = login("ivan@example.org");
        mvc.perform(post("/api/notifications/" + notification + "/open").cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.bugId").value(bug.id().toString()));
        assertThat(jdbc.queryForObject("SELECT is_read FROM notifications WHERE id=?", Boolean.class, notification)).isTrue();
        jdbc.update("UPDATE members SET active=false WHERE id=?", f.developerMemberId());
        mvc.perform(post("/api/notifications/" + notification + "/open").cookie(developer.cookie())
                .header("X-CSRF-Token", developer.csrf())).andExpect(status().isNotFound());
        mvc.perform(get("/api/bugs/" + bug.id()).cookie(developer.cookie())).andExpect(status().isNotFound());
    }

    @Test
    void readAllOnlyChangesOwnNotifications() {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        notificationService.readAll(f.developerUserId());
        assertThat(jdbc.queryForObject("SELECT is_read FROM notifications WHERE bug_id=? AND event='CONFIRMED'", Boolean.class, bug.id())).isTrue();
        assertThat(jdbc.queryForObject("SELECT is_read FROM notifications WHERE bug_id=? AND event='CREATED'", Boolean.class, bug.id())).isFalse();
        assertThatThrownBy(() -> notificationService.list(f.developerUserId(), -1)).isInstanceOf(ApiException.class);
    }

    @Test
    void summaryFiltersAndOverdueSortAgree() {
        WorkFixture f = workFixture();
        BugView late = openWorkBug(f, f.developerMemberId());
        BugView urgent = openWorkBug(f, f.otherMemberId());
        BugView closed = openWorkBug(f, f.developerMemberId());
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        jdbc.update("UPDATE bugs SET deadline=?, priority='LOW' WHERE id=?", today.minusDays(1), late.id());
        jdbc.update("UPDATE bugs SET deadline=?, priority='URGENT' WHERE id=?", today.plusDays(2), urgent.id());
        jdbc.update("UPDATE bugs SET deadline=?, status='CLOSED' WHERE id=?", today.minusDays(2), closed.id());
        var summary = insightService.summary(f.developerUserId(), f.projectId(), null);
        assertThat(summary.total()).isEqualTo(3);
        assertThat(summary.overdue()).isEqualTo(1);
        assertThat(summary.statuses().get(BugStatus.OPEN)).isEqualTo(2);
        assertThat(summary.nearestDeadline()).isEqualTo(today.plusDays(2));
        var all = insightService.list(f.developerUserId(), f.projectId(), null, null, null, null, null, false, 0);
        assertThat(all.items().getFirst().id()).isEqualTo(late.id());
        var filtered = insightService.list(f.developerUserId(), f.projectId(), null, BugStatus.OPEN, null, f.developerMemberId(), null, true, 0);
        assertThat(filtered.items()).hasSize(1);
        assertThat(filtered.items().getFirst().id()).isEqualTo(late.id());
        assertThat(filtered.items().getFirst().overdue()).isTrue();
        assertThat(insightService.list(f.developerUserId(), f.projectId(), "%", null, null, null, null, false, 0).total()).isZero();
        assertThat(insightService.list(f.developerUserId(), f.projectId(), urgent.code(), null, null, null, null, false, 0).total()).isEqualTo(1);
    }

    @Test
    void remindersAreOncePerDayAndReviewGoesToReviewer() {
        WorkFixture f = workFixture();
        BugView late = openWorkBug(f, f.developerMemberId());
        BugView review = openWorkBug(f, f.developerMemberId());
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        jdbc.update("UPDATE bugs SET deadline=? WHERE id=?", today.minusDays(1), late.id());
        jdbc.update("UPDATE bugs SET deadline=?, status='IN_REVIEW' WHERE id=?", today.plusDays(1), review.id());
        reminderWorker.tick(); reminderWorker.tick();
        assertThat(jdbc.queryForList("SELECT recipient_id FROM notifications WHERE bug_id=? AND event='OVERDUE'", UUID.class, late.id()))
                .containsExactly(f.developerMemberId());
        assertThat(jdbc.queryForList("SELECT recipient_id FROM notifications WHERE bug_id=? AND event='DEADLINE_TOMORROW'", UUID.class, review.id()))
                .containsExactly(f.reviewerMemberId());
    }

    @Test
    void mailFailureRetriesWithoutLosingNotification() {
        WorkFixture f = workFixture();
        BugView bug = openWorkBug(f, f.developerMemberId());
        jdbc.update("UPDATE notifications SET email_pending=false");
        UUID id = jdbc.queryForObject("SELECT id FROM notifications WHERE bug_id=? AND event='CONFIRMED'", UUID.class, bug.id());
        jdbc.update("UPDATE notifications SET email_pending=true WHERE id=?", id);
        var sender = org.mockito.Mockito.mock(org.springframework.mail.javamail.JavaMailSender.class);
        org.mockito.Mockito.doThrow(new org.springframework.mail.MailSendException("offline"))
                .doNothing().when(sender).send(org.mockito.ArgumentMatchers.any(org.springframework.mail.SimpleMailMessage.class));
        var worker = new ru.hits.bugtrack.service.NotificationMailWorker(jdbc, sender,
                new TransactionTemplate(transactionManager), "test@example.org", "http://localhost:8080");
        worker.tick();
        assertThat(jdbc.queryForObject("SELECT email_pending FROM notifications WHERE id=?", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT email_attempts FROM notifications WHERE id=?", Integer.class, id)).isEqualTo(1);
        jdbc.update("UPDATE notifications SET email_next_attempt_at=now() WHERE id=?", id);
        worker.tick();
        assertThat(jdbc.queryForObject("SELECT email_pending FROM notifications WHERE id=?", Boolean.class, id)).isFalse();
        assertThat(jdbc.queryForObject("SELECT email_sent_at IS NOT NULL FROM notifications WHERE id=?", Boolean.class, id)).isTrue();
        org.mockito.Mockito.verify(sender, org.mockito.Mockito.times(2)).send(org.mockito.ArgumentMatchers.any(org.springframework.mail.SimpleMailMessage.class));
    }

    @Test
    void reviewerReturnsAndAcceptsOnlyTheCurrentAttempt() {
        WorkFixture f = workFixture();
        BugView work = workingBug(f);
        BugView review = bugService.submit(f.developerUserId(), work.id(), fixData(work, f.releaseId()));
        FixView first = bugService.fixes(f.managerUserId(), work.id()).getFirst();
        assertThatThrownBy(() -> bugService.review(f.developerUserId(), work.id(),
                new ReviewFixRequest(review.revision(), first.id(), true, null))).isInstanceOf(ApiException.class);
        BugView returned = bugService.review(f.managerUserId(), work.id(),
                new ReviewFixRequest(review.revision(), first.id(), false, "Ошибка остаётся"));
        assertThat(returned.status()).isEqualTo(BugStatus.RETURNED);
        var resumed = bugService.resume(f.developerUserId(), work.id(), new BugRevisionRequest(returned.revision()));
        var current = bugService.submit(f.developerUserId(), work.id(), fixData(resumed, f.releaseId()));
        FixView second = bugService.fixes(f.managerUserId(), work.id()).getFirst();
        assertThatThrownBy(() -> bugService.review(f.managerUserId(), work.id(),
                new ReviewFixRequest(current.revision(), first.id(), true, null))).isInstanceOf(ApiException.class);
        var closed = bugService.review(f.managerUserId(), work.id(),
                new ReviewFixRequest(current.revision(), second.id(), true, null));
        assertThat(closed.status()).isEqualTo(BugStatus.CLOSED);
        assertThat(closed.resolution()).isEqualTo(Resolution.FIXED);
        assertThat(insightService.summary(f.managerUserId(), f.projectId(), f.releaseId()).total()).isEqualTo(1);
        assertThat(insightService.list(f.managerUserId(), f.projectId(), null, BugStatus.CLOSED,
                null, null, f.releaseId(), false, 0).items()).hasSize(1);
        assertThat(jdbc.queryForList("select recipient_id from notifications where bug_id=? and event='FIX_ACCEPTED'",
                UUID.class, work.id())).containsExactlyInAnyOrder(f.reviewerMemberId(), f.developerMemberId());
    }
}
