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
        return bugs.countByassigneeIdAndStatusInAndIdNot(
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
}
