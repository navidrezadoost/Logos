# سند معماری جامع Logos — Organization, Project, Team, Access, Branching, Review & Handoff

**وضعیت:** Architecture Proposal / Ready for source-impact discovery, **NOT approved for implementation**  
**تاریخ:** 2026-11-29  
**معماری محصول:** توسعه در همان برنامهٔ واقعی Penpot 2.19.3 در `~/Documents/Github/Logos-Penpot-Native`؛ بدون Docker و بدون ساخت Editor موازی.  
**مبنای پذیرش فعلی:** اجرای بومی روی `http://127.0.0.1:3449/`، تأیید P0-008B در commit `e9f21b8c615743959c67a91dea7cd4a880e18669` بر اساس گزارش کاربر.  
**تذکر:** مدل این سند طراحی پیشنهادی است، نه ادعای وجود این موجودیت‌ها یا قابلیت Branching/Merge در Repository پین‌شده.

## 1. تصمیم‌های محصول: پذیرفته‌شده، تفسیرشده و باز

### قطعی بر اساس پاسخ‌های Product Owner

- هر کاربر امکان ایجاد Organization دارد؛ سازنده Owner است و انتقال مالکیت با تأیید ممکن است.
- Project یا به Organization تعلق دارد یا مستقل است؛ پروژه مستقل هم Owner، نام، توضیحات، لوگو، اعضا، تیم‌ها و نقش‌های خود را دارد؛ انتقال پروژه میان حالت‌ها به‌صورت کنترل‌شده مجاز است.
- Organization چند Project و چند Team دارد؛ هر Project چند File و چند Team و عضو مستقیم دارد.
- Team سازمانی پیش از اتصال به Project سازمانی باید به همان Organization تعلق داشته باشد.
- تیم محلی Project مستقل نیز مجاز است. مدل Team مستقل و چندسازمانی در مرحلهٔ اول مجاز نیست.
- افزودن مستقیم اشخاص به Project سازمانی، بدون عضویت عمومی در Organization، مجاز است؛ این اشخاص صرفاً در Project مجازند.
- عضویت در Organization به خودی خود دسترسی محتوایی به همهٔ Projectها نمی‌دهد.
- نقش‌ها **ثابت** و دارای Permissionهای ازپیش‌تعریف‌شده‌اند؛ هیچ UI برای روشن/خاموش‌کردن Permission یک کاربر وجود ندارد؛ یک شخص می‌تواند در Scopeهای مختلف Roleهای متفاوتی داشته باشد.
- Head of Design می‌تواند خود فایل اصلی را ویرایش کند، Review و تصمیم Merge را انجام دهد.
- Design Review پیش‌فرض در Project تعریف می‌شود و هر File می‌تواند با اجازهٔ نقش مجاز از آن Override بگیرد.
- Branch از Main یا Branch/نسخهٔ قدیمی ممکن است؛ Branch نام، Semantic Version و Contributorهای متعدد دارد.
- در Review، تعداد Approverها قابل تنظیم است (پیش‌فرض ۱)، Rejected و Changes Requested از هم جدا هستند.
- Source/Contributor/Reviewer/Developer Handoff و گفتگوها باید در تاریخچهٔ شکل‌ها و Componentهای ادغام‌شده قابل مشاهده باشند.
- Developer در Handoff روی Snapshot مشخص بازخورد ثبت می‌کند؛ Designer وضعیت موارد را Resolve می‌کند و Developer نتیجه را تأیید می‌کند.
- زمان نهایی Merge و بستن Branch در جریان عادی در کنترل Designer است، اما Server باید تمام Gateهای Review و Handoff را اعمال کند.
- حذف Branch بعد از Merge نباید تاریخچه و امکان ایجاد Branch جدید از نسخه‌های قبلی را نابود کند.

### پیش‌فرض‌های طراحی که هنوز تأیید نهایی نشده‌اند

1. **Role taxonomy:** Product Designer حذف می‌شود؛ UX/UI Designer باقی می‌ماند و اجازهٔ Submit Review دارد؛ UX Researcher به‌صورت موقت در فهرست می‌ماند تا وضعیتش روشن شود. پیام مربوط به سؤال ۱۷ عبارت متناقض/ناتمام داشت.
2. **Project membership conflict:** در هر Scope، Role مستقیم فرد بر Grant تیمی غلبه دارد؛ در غیاب Role مستقیم، Grantهای تیمی در سقف مجوزهای Organization/Project محاسبه می‌شوند؛ بدون Grant معتبر دسترسی صفر است. این Rule پیشنهادی است، نه مصوب.
3. **Design file ownership:** Project مالک مدیریتی Main است؛ Designer مسئول Branch/File است، نه مالک دائمی دارایی.
4. **Review / Handoff order:** مسیر پیش‌فرض `Design Review → Handoff (if required) → Merge` است. Handoff بدون Review یا بعد از Merge باید محصولاً مشخص شود.
5. **Merge authority:** Designer دارای نقش مجاز می‌تواند پس از عبور Gateها درخواست Merge و زمان اجرای آن را تعیین کند؛ Head از اختیار عالی Review، ویرایش Main و Merge برخوردار است. آیا Head حق Override بدون درخواست Designer دارد، هنوز تصمیم نشده است.
6. **Delete semantics:** «حذف Branch» به معنای Close/Archive و مخفی‌شدن از فهرست فعال است، نه حذف فیزیکی Snapshotها یا Audit.

## 2. مدل مفهومی و قوانین سلسله‌مراتبی

```mermaid
flowchart TD
  P[Profile / Identity] -->|owns| O[Organization]
  P -->|owns| SP[Standalone Project]
  O -->|contains| OP[Organization Project]
  O -->|contains| OT[Organization Team]
  SP -->|owns| LT[Project-local Team]
  OT -->|assigned to, same org only| OP
  P -->|direct membership| OM[Organization Membership]
  OM --> O
  P -->|direct membership| PM[Project Membership]
  PM --> OP
  PM --> SP
  OP --> F[Design File]
  SP --> F
  F --> MAIN[Main / published baseline]
  F --> BR[Design Branches]
  BR --> SNAP[Immutable Snapshots / SemVer]
  BR --> REVIEW[Design Reviews]
  BR --> HANDOFF[Developer Handoffs]
  BR --> MERGE[Merge Requests]
  MAIN --> PAGE[Pages / Shapes / Components]
```

قواعد:

- `Organization 1:N Project`، ولی `Project.organization_id` برای مستقل‌ها خالی است؛ Project دقیقاً یک دامنهٔ مالکیت دارد.
- `Organization 1:N Team` برای تیم سازمانی؛ `StandaloneProject 1:N Team` برای تیم محلی؛ هر Team فقط یک Home Scope دارد.
- `Project N:M OrganizationTeam` فقط با `team.organization_id == project.organization_id`؛ برای Project مستقل فقط تیم‌های محلی خودش یا افراد مستقیم.
- `Project 1:N DesignFile` و `DesignFile 1:N Branch`؛ `Page` و `Shape` از Document واقعی Penpot بیرون کشیده یا در DB موازی بازنویسی نمی‌شوند.
- Direct Project Member ممکن است Organization Member نباشد؛ چنین دسترسی نباید به Org Directory یا Projectهای دیگر سرایت کند.
- Team membership، Project access و Organization role همگی از لحاظ زمانی قابل‌لغو هستند؛ بعد از لغو، API/WS/Export/Thumbnail/Dev Inspect باید مجدداً Authorize کنند.

## 3. Bounded Contextها

| Context | مسئولیت | مرزها |
|---|---|---|
| Identity & Authentication | حساب، نشست، دعوت‌نامه، احراز هویت | از سیستم فعلی Penpot استفاده و فقط در صورت نیاز افزونهٔ سازگار ایجاد شود |
| Organization Governance | سازمان، Ownership، کارکنان/اعضای سازمان، Teamهای سازمانی، Audit | OrgMember با EmployeeRecord یکسان نیست |
| Project Management | Project مستقل/سازمانی، لوگو، توضیح، انتقال، اعضای مستقیم و تیمی | بدون ذخیرهٔ مجدد File Document |
| Authorization | Role Registry ثابت، Permission Resolver، Scope Boundaries | Server-authoritative؛ UI تنها نمایش است |
| Design File & Branch | Main، Branch، Parent Snapshot، Name، Version، Contributors | Editor اصلی Penpot نگه داشته شود |
| Versioning & Provenance | Snapshot تغییرناپذیر، Shape/Component lineage، تاریخچه، Attribution | نسخهٔ تجاری SemVer از revision داخلی جدا باشد |
| Review | Review Request، Reviewer Decision، Approval Gate، Comments | Approval به snapshot هش‌شده متصل است |
| Developer Handoff | Developer assignee، Mention، Comment، Resolve/Verify، Dev Mode | تأیید Handoff به‌معنای مجوز خودکار Merge نیست |
| Merge | Diff، Conflict، Three-way Merge، Atomic Apply، Recovery | تا اثبات سازگاری Penpot، Merge خودکار ممنوع |
| Notification | In-app notification، mentions، outbox، delivery tracking | ایمیل اختیاری و به SMTP وابسته است |
| Audit & Compliance | append-only event log، retention، attribution | خارج از حذف منطقی Branch باقی می‌ماند |

## 4. مدل دادهٔ منطقی (نه SQL مهاجرت آماده)

### Organization & Project

**Organization**(`id`, `slug`, `name`, `description`, `logo_asset_id`, `created_by_profile_id`, `owner_profile_id`, `status`, `created_at`, `updated_at`, `deleted_at`)

**OrganizationMember**(`org_id`, `profile_id`, `role_code`, `status`, `joined_at`, `invited_by`, `revoked_at`) — یکتا روی `(org_id,profile_id)` برای عضویت فعال.

**OrganizationEmployee**(`id`, `org_id`, `profile_id`, `display_name`, `employment_reference?`, `status`) — تنها برای مفهوم «کارمند»، جدا از Grant؛ عدم وجود رکورد کارمند نباید مانع Project collaborator خارجی شود.

**Project**: گسترش سازگار مدل موجود با `organization_id NULL`, `owner_profile_id`, `name`, `description`, `logo_asset_id`, `status`, `review_policy_id`, `created_by_profile_id`, `created_at`, `updated_at`. `team_id` فعلی Penpot و رابطه‌های آن در زمان مهاجرت بدون Audit حذف نمی‌شود.

**ProjectMember**(`project_id`, `profile_id`, `role_code`, `membership_origin`, `status`, `invited_by`, `joined_at`, `revoked_at`)؛ عضویت مستقیم شخص.

**Team**(`id`, `name`, `created_by`, `organization_id NULL`, `local_project_id NULL`, `status`): یک و فقط یک Scope مالکیت با `CHECK` و FK معتبر؛ برای Org Project تیم محلی بدون تخصیص Org پذیرفته نیست.

**TeamMember**(`team_id`, `profile_id`, `status`, `joined_at`, `revoked_at`).

**OrganizationTeamGrant**(`org_id`, `team_id`, `role_code`, `assigned_by`, `status`) — نقش گروهی ثابت در سازمان؛ برای همهٔ اعضای معتبر Team اعمال می‌شود، مگر سیاست Resolve خلاف آن تعیین شود.

**ProjectTeamGrant**(`project_id`, `team_id`, `role_code`, `assigned_by`, `status`) — عضویت و Role Team در Project؛ Project سازمانی ملزم به عضویت همان Team در Organization است.

**Invitation**(`id`, `target_scope_type`, `target_scope_id`, `email`, `requested_role_code`, `inviter_id`, `expires_at`, `status`, `accepted_profile_id`)؛ شناسه و Token فقط Hash شده و Scoped، با expiry و idempotency.

**Asset**(`id`, `owner_scope`, `storage_key`, `sha256`, `mime`, `size`) برای لوگو؛ مسیر امن و کنترل MIME و SVG.

### Branch, Versions, Review, Handoff, Merge

**DesignFileRoot**(`id`, `project_id`, `main_native_file_id`, `created_by`, `review_policy_override`, `created_at`) — وابسته به Native File فعلی، بدون تغییر Document Format.

**DesignBranch**(`id`, `file_root_id`, `name`, `slug`, `created_by`, `responsible_designer_id`, `working_native_file_id`, `parent_snapshot_id`, `base_main_snapshot_id`, `current_revision`, `status`, `created_at`, `closed_at`)؛ یکتایی Name در Root بین Branchهای فعال؛ حذف منطقی.

**BranchContributor**(`branch_id`, `profile_id`, `added_by`, `role_on_branch`, `joined_at`, `removed_at`)؛ مجوز ورود تنها توسط Branch Owner یا نقش مجاز؛ Contributor باید در Project دارای دسترسی حداقلی باشد یا Invite محدود بگیرد.

**DesignSnapshot**(`id`, `file_root_id`, `branch_id NULL`, `native_revision`, `content_hash`, `storage_ref`, `semver`, `tagged_by`, `tagged_at`, `parent_snapshot_id`, `is_immutable`)؛ `semver` در طول یک Branch یکتا و افزایشی؛ Main Release Tags در Namespace جدا.

**ReviewPolicy**(`id`, `project_id`, `required`, `required_approvals`, `allow_self_approval=false`, `require_handoff`, `override_allowed_roles`, `version`) و `FileReviewPolicyOverride` با هویت و دلیل تغییر؛ تنظیم Policy به معنای Permission Toggle برای User نیست.

**DesignReview**(`id`, `branch_id`, `snapshot_id`, `requested_by`, `status`, `requested_at`, `completed_at`, `policy_version`) و **ReviewDecision**(`review_id`, `reviewer_id`, `decision`, `comment`, `decided_at`, `snapshot_hash`)؛ تصمیم‌ها برای تغییرات Snapshot جدید باید stale شوند.

**Handoff**(`id`, `branch_id`, `snapshot_id`, `assigned_developer_id`, `requested_by`, `status`, `opened_at`, `accepted_at`)؛ Developer مشخص باید مجاز و Account او فعال باشد.

**ReviewThread / Comment**(`id`, `scope_type`, `scope_id`, `page_id`, `shape_id`, `component_id`, `author_id`, `body`, `status`, `created_at`, `resolved_by`, `resolved_at`, `verified_by`, `verified_at`, `blocking`)؛ هر Comment به Snapshot/Shape هویت‌دار وصل و بعد از Merge قابل خواندن است. Resolve توسط Designer؛ Verify توسط Developer/Reviewer مرتبط.

**MergeRequest**(`id`, `branch_id`, `source_snapshot_id`, `target_main_snapshot_id`, `requested_by`, `status`, `merge_mode`, `policy_version`, `created_at`, `completed_at`) و **MergeAttempt**(`id`, `merge_request_id`, `base_hash`, `main_hash`, `branch_hash`, `conflict_report`, `result_snapshot_id`, `status`, `performed_by`)؛ Retry idempotent.

**ShapeChangeProvenance**(`file_root_id`, `snapshot_id`, `page_id`, `shape_id`, `component_id NULL`, `change_id`, `actor_id`, `source_branch_id`, `review_id NULL`, `handoff_id NULL`, `merge_request_id NULL`, `action_type`, `changed_at`)؛ One-to-many، نه یک «مالک تغییر» برای Shape. برای تغییر/حذف/rename و تغییر ID، نگاشت پایدار `ObjectIdentityMap` لازم است.

**Notification**(`id`, `recipient_profile_id`, `kind`, `target_type`, `target_id`, `actor_id`, `status`, `created_at`, `read_at`)؛ **OutboxEvent**(`id`, `aggregate_type`, `aggregate_id`, `event_type`, `payload_redacted`, `created_at`, `delivered_at`)؛ **AuditEvent**(`id`, `actor_id`, `scope`, `action`, `before_hash`, `after_hash`, `timestamp`, `request_id`, `metadata`) به‌صورت append-only.

### Constraintها و شاخص‌ها

- FK و UNIQUE و CHECK برای Scope، Role ثابت، Version و Status.
- ایندکس `(org_id,status)`, `(project_id,status)`, `(file_root_id,status)`, `(branch_id,semver)`, `(recipient_profile_id,status,created_at)`, `(scope,actor_id,timestamp)`.
- Soft-deletion و عضویت‌های غیرفعال در Queryهای ACL فیلتر شوند.
- هر فایل فقط یک Main فعال دارد؛ هر نسخه و Approval به Digest/Snapshot معین متصل است.
- یک Business Transaction برای انتقال مالکیت/گروه/پروژه؛ No orphan teams or file roots.
- تیم سازمانی یک Org Home Scope دارد؛ Cross-Org grant در V1 مردود.
- رفرنس‌های Snapshot، Merge، Comment، Audit با حذف منطقی Branch حذف نشوند.

## 5. نقش‌های ثابت، Permissionها و Resolution

**Roleهای Governance:** `ORG_OWNER`, `ORG_ADMIN`, `PROJECT_OWNER`, `PROJECT_ADMIN`.  
**Roleهای Design:** `HEAD_OF_DESIGN`, `UX_UI_DESIGNER`, `UX_RESEARCHER` (مشروط به تأیید نهایی), `DEVELOPER`.  
**حذف پیشنهادی:** `PRODUCT_DESIGNER`؛ نام‌ها با Role Registry ثابت Versioned مدیریت شوند، نه Custom Role یا Toggle کاربر.

| Capability | Org Owner/Admin | Project Owner/Admin | Head of Design | UX/UI Designer | UX Researcher (موقت) | Developer |
|---|---|---|---|---|---|---|
| مدیریت Scope و عضویت | در Org | در Project | خیر | خیر | خیر | خیر |
| مشاهده فایل Project مجاز | فقط با policy صریح یا مجوز محتوا | بله | بله | بله | بله | بله در محدوده Dev |
| ساخت/ویرایش Branch | با Role طراحی جداگانه | در صورت Role طراحی | بله | بله | طبق تصمیم | خیر |
| ویرایش Main | تنها با مجوز طراحی مرتبط | در صورت Role طراحی | بله | فقط وقتی Review غیرفعال و مجاز باشد | خیر | خیر |
| درخواست Review | در صورت Contributor بودن | در صورت Contributor بودن | بله | بله | طبق تصمیم | خیر |
| Approve/Reject Review | در صورت دارابودن نقش Reviewer مشخص | در صورت Role Reviewer | بله | خیر | خیر | خیر |
| Merge after gates | با مجوز صریح Merge | با مجوز صریح Merge | بله | نیازمند تصمیم Merge Authority | خیر | خیر |
| Mention/Handoff Developer | در صورت Role طراحی | در صورت Role طراحی | بله | بله | طبق تصمیم | خیر |
| Comment/Verify Handoff | اختیاری | اختیاری | بله | در صورت Contributor بودن | طبق تصمیم | بله برای Handoff اختصاص‌یافته |
| Dev Mode/Inspect | با مجوز دسترسی | با مجوز دسترسی | بله | بله | طبق تصمیم | بله |

**توجه:** جدول فهرست اولیهٔ Role-Contract است؛ هیچ Owner صرفاً به‌دلیل مالکیت Organization نباید به‌طور ناخواسته Design File محرمانه را Export یا Inspect کند. نقش‌های Governance و Content Access جدا هستند. هیچ Capability به‌صورت Toggle برای یک عضو ارائه نمی‌شود.

**پیشنهاد Resolver برای ابهام سؤال ۹:**

```text
if not account.active or suspended or resource.deleted: DENY
if not valid scoped membership: DENY
if direct_project_role exists: project_role = DIRECT_ROLE
else: project_role = JOIN_APPROVED_TEAM_GRANTS(project, active_team_memberships)
project_perms = STATIC_ROLE_CAPABILITIES[project_role]
org_ceiling = ORG_POLICY_CEILING(project.organization) if organization else ALL
result = project_perms INTERSECT org_ceiling INTERSECT resource_scope_constraints
apply separation_of_duties, snapshot_gate, invitation_expiry, explicit restrictions
```

`JOIN_APPROVED_TEAM_GRANTS` و اثر Head Role گروهی نیازمند تصمیم نهایی‌اند؛ پیشنهاد حداقل دسترسی، بدون ارث‌بری خودکار Project Access از OrgMember. در صورت نبود role مستقیم و چند Team، رزولوشن نباید بسته به ترتیب Query متغیر باشد. به‌روزرسانی Membership باید Cache و WebSocket و Link Access را invalidate کند.

## 6. Collaboration و Contributorها

- Branch creator می‌تواند Head of Design و سایر UX/UI Designerهای مجاز را به Branch دعوت کند؛ ثبت Contributor شامل `profile_id`, `joined_at`, `removed_at` است.
- Branch Contributorها از Edit Permission در محدوده همان Branch برخوردارند، نه Main.
- Collaboration همزمان از مکانیزم native Penpot استفاده می‌کند؛ تغییرات همزمان باید ثبت و مرتبط با Actor/Revision شوند.
- برای توسعهٔ Core Collaboration یا OT/CRDT جدید هیچ مجوزی صادر نشده است.
- اعضای تیم که Project Grant ندارند حتی اگر نام Branch را بدانند نباید بتوانند از طریق Deep Link، Exporter یا API آن را باز کنند.
- حذف عضو بلافاصله دسترسی آینده را قطع می‌کند؛ تاریخچهٔ تغییرات انجام‌شده باقی می‌ماند.

## 7. SemVer و تبار نسخه‌ها

- Branch یک `name` انسانی و یک `branch_id` تغییرناپذیر دارد: نمونه `feature/checkout`.
- هر Branch یک Working Revision صعودی دارد (مثلاً `revision=104`) که با Penpot Save مرتبط است؛ این Revision **SemVer نیست**.
- Designer می‌تواند در نقاط معنادار یک Snapshot تغییرناپذیر را `0.1.0`, `0.2.0`, `1.0.0-rc.1`, `1.0.0` نام‌گذاری کند.
- SemVer در Namespace `(file_root_id,branch_id)` یکتا است و یک Label هرگز به Payload جدید دیگری reassigned نمی‌شود.
- Main نسخهٔ منتشرشدهٔ مستقل دارد (مثلاً `main@2.1.0`). Branch Source با `(parent_branch_id,parent_snapshot_id,base_main_snapshot_id)` ثبت می‌شود.
- تغییر SemVer با Action تاییدشده و قوانین SemVer 2.0.0 (Major/Minor/Patch + prerelease/build metadata) انجام می‌شود؛ انتخاب Major/Minor/Patch توسط Role مجاز و همراه با Change Note است.
- نام Branch قابل تغییر است؛ ID، Snapshot Hash، Review History و Links نباید از بین بروند.
- Branch جدید می‌تواند از هر Snapshot تاریخی دسترس‌پذیر منشعب شود، حتی پس از Merge/Archive Parent، بدون ویرایش Parent.
- Branchی که Merge شده می‌تواند از فهرست فعال حذف شود؛ Snapshotها immutable و قابل بازیابی برای Branch فرزند می‌مانند.

مثال:

```text
Main  v2.0.0  ──────◉──────────────◉  v2.1.0
                    │              ▲
                    └─ feature/auth │
                         v0.1.0 ── v1.0.0 ── review ── merge
                                  └─ feature/auth-variant v0.1.0
```

## 8. State Machine: Review، Handoff و Merge مستقل

برای جلوگیری از State انفجاری سه Aggregate مستقل بسازیم:

**Branch:** `OPEN → FROZEN_FOR_REVIEW → OPEN (changes requested)` یا `MERGED → ARCHIVED`; `ABANDONED` مجاز با Audit، نه پاک‌سازی Snapshot.

**Review:** `DRAFT → REQUESTED → IN_REVIEW → {CHANGES_REQUESTED, REJECTED, APPROVED}`. برای تغییر Snapshot جدید، Approval قبلی `STALE` و Re-review لازم است.

**Handoff:** `NOT_STARTED → REQUESTED → IN_PROGRESS → {CHANGES_REQUESTED, ACCEPTED}`. هر Comment مانع‌دار باید `OPEN → RESOLVED_BY_DESIGNER → VERIFIED_BY_ASSIGNED_DEVELOPER` را طی کند. Developer می‌تواند Resolution را Reopen کند.

**Merge:** `DRAFT → VALIDATING → {WAITING_APPROVAL, WAITING_HANDOFF, CONFLICTED, READY} → MERGING → {MERGED, FAILED_RETRYABLE}`. سرور مجوز، snapshot hash و main revision را در لحظهٔ اجرا بازبینی می‌کند.

**پیشنهاد پیش‌فرض:**

```mermaid
flowchart TD
  EDIT[Branch / Editing] --> TAG[Tag immutable version]
  TAG --> REQ[Request review]
  REQ --> HEAD[Head of Design reviews]
  HEAD -->|changes requested| EDIT
  HEAD -->|rejected| REJ[Rejected review - branch retained]
  HEAD -->|approved| HAND{Handoff required?}
  HAND -->|yes| ASSIGN[Designer selects Developer and mentions]
  ASSIGN --> DEV[Developer comments / inspect]
  DEV -->|needs changes| FIX[Designer fixes & resolves]
  FIX --> VERIFY[Developer verifies]
  VERIFY -->|reopen| FIX
  VERIFY -->|accepted| READY[Merge eligible]
  HAND -->|no| READY
  READY --> GATE{Snapshot unchanged? ACL? Main current? Conflicts?}
  GATE -->|conflict| CONFLICT[Rebase / manual resolution / renewed review]
  CONFLICT --> EDIT
  GATE -->|pass and designer initiates| MERGE[Atomic merge into Main]
  MERGE --> ARCH[Archive/close branch per designer choice]
```

**Merge invariantها:**

- Approved snapshot hash دقیقاً همان payload Merge باشد.
- Self-review در پیش‌فرض ممنوع؛ Contributorهای Branch مجاز به Approval خود نیستند حتی اگر عضو Team با Role Head باشند (Separation of Duties).
- `required_approvals` به تعداد Reviewer یکتای معتبر رسیده باشد.
- اگر Handoff برای File لازم است، تنها Assigned Developer می‌تواند آن را ACCEPT کند و تمام Blocking Threadها Verified شده باشند.
- Approval Developer = تأیید Handoff، نه `can_merge` و نه اجازهٔ ویرایش Main.
- Merge در شرایط تغییر جدید Main باید Rebase/Conflict/Review معتبر را کنترل کند؛ main با lock و compare-and-swap در یک مسیر Transactional به‌روزرسانی شود.
- قبل از Merge snapshot امن از Main ثبت شود؛ عدم تکمیل Merge نباید Main ناقص تولید کند.
- Delete پس از Merge صرفاً logical archive باشد؛ Provenance و Report قابل رجوع بماند.

## 9. سه‌طرفه Merge، Conflict و Attribution

Diff مبنا: `BASE`, `CURRENT_MAIN`, `BRANCH_SNAPSHOT`.

- اگر Main نسبت به Base روی Object/Property مورد تغییر Branch دست نخورده: تغییر Branch قابل اعمال با Validation است.
- اگر Branch و Main هر دو یک property را به مقدار یکسان تغییر داده‌اند: idempotent، ثبت Attribution هر دو طبق Change Log.
- اگر مقدارها متفاوت است یا parent/child/Component dependency حذف شده: Conflict؛ Merge خودکار ممنوع تا Resolve.
- تشخیص conflict برای create/delete/move/rename/property changes، pages، shape hierarchy، instances، libraries، variables و references لازم است.
- Auto Merge تنها بعد از اثبات همهٔ قواعد serialization و referential integrity در نسخهٔ واقعی Penpot مجاز است. در MVP می‌توان **Review + Handoff + Snapshot + Manual Merge Proposal** را راه انداخت ولی ادعای Merge Engine کامل نکرد.
- Phase 1 Merge پیشنهاد: merge کامل Branch با Conflict blocking؛ Phase 2: منتخب Page/Shape بعد از Data Model و Permission acceptance.
- برای هر Shape/Component پس از Merge، Inspector/History باید `created_by`, `modified_by[]`, `source_branch`, `source_version`, `reviewed_by[]`, `review_status`, `handoff_developer`, `comment_threads`, `merged_at` را از Provenance داده‌های مرتبط نمایش دهد. Snapshot/Shape IDها باید پایدار یا با IdentityMap قابل بازیابی باشند.
- اگر یکی از چند Contributor در همان Object مشارکت کرده، Attribution چند‌نفره ثبت شود؛ یک «Designer نهایی» جایگزین تاریخچهٔ واقعی نشود.

## 10. UX و Navigation

```text
Logos
├── My Projects (Standalone)
│   └── Project details [Logo, Description, Owner, Members, Teams, Roles]
│       └── Files
│           └── Main | Branches | Reviews | Handoffs | History
├── Organizations
│   └── Organization details [Logo, Description, Owner, Employees, Members, Teams]
│       ├── Teams [Organization Team Role]
│       ├── Projects
│       │   └── Project details [Members, Teams, Roles, Policy]
│       │       └── Files → Main / Branches / Review / Handoff
│       ├── Invitations
│       └── Activity / Audit
└── Notifications [Mentions, Review requests, Handoff comments, Approvals]
```

- Team membership و Team role در UI از Project direct membership جدا نمایش داده شوند.
- هر عضو در کارت Project، Source of Access خود را ببیند: `Direct: UX/UI Designer` یا `Via Team: Developer`؛ Permission Toggle مجاز نیست.
- Design File Header: Branch switcher، Main Version، Named Branch + SemVer، Contributor avatars، Review status، Handoff status، Merge action gated.
- Review UI: Base/Main/Branch compare و Shape/Component difference summary؛ Comments anchored به Page/Shape/Snapshot.
- Handoff UI: Inspect/Dev Mode، mention Developer، Notification، comment/resolution/reopen/accept، Handoff log.
- History Panel: این Shape را چه کسی ساخت، چه کسانی تغییر دادند، کدام Reviewer تأیید کرد و کدام Developer تحویل گرفت.
- UI باید stateهای pending، revoked، archived، conflict، unauthorized و stale review را از empty state متمایز کند.

## 11. API/RPC Contract Sketch — نام‌های پیشنهادی نه Endpoint موجود

```text
org.create / org.update / org.transfer-owner / org.get / org.list
org.member.invite / org.member.assign-role / org.member.revoke
team.create-org / team.create-project-local / team.add-member / team.remove-member
org.team.assign-role / org.team.revoke
project.create-standalone / project.create-in-org / project.transfer-scope
project.member.add / project.member.assign-role / project.member.revoke
project.team.assign / project.team.revoke
project.review-policy.get / project.review-policy.update
file.review-policy.override
branch.create(from_snapshot_id, name) / branch.invite-contributor / branch.tag-version
branch.list / branch.archive / branch.create-from-historical-snapshot
review.request(snapshot_id) / review.decide / review.list
handoff.request(snapshot_id, assigned_developer_id) / handoff.comment / handoff.resolve / handoff.verify / handoff.accept
merge.preview / merge.validate / merge.resolve-conflict / merge.execute(expected_main_revision, source_snapshot_id, idempotency_key)
provenance.get(shape_id, snapshot_id) / history.list
notifications.list / notifications.mark-read
```

برای تمام RPCها: Authentication، Scope authorization، input schema validation، idempotency، Audit، optimistic concurrency، pagination و per-resource query filtering. هیچ تغییر RPC/DB بدون بررسی واقعی Source و داده‌های فعلی انجام نشود.

## 12. Migration Strategy — حفاظت از Penpot سالم

1. **P0-008C-ARCH:** Source audit دقیق 2.19.3، ریشهٔ Membership و Permission Checks، Full File/Save Pipeline، Version API، Comments، Share Links، Export و WebSocket. تثبیت ADR و تصمیم‌های باز. هیچ Schema/UI تغییر نکند.
2. **P0-010:** SQL migrations افزایشی برای Organization و عضویت‌ها؛ API با Feature Flag خاموش؛ Backfill روی Database نسخهٔ پشتیبان آزمایشی. مدل Team/Project فعلی حفظ شود.
3. **P0-011:** Project Standalone و Organization Project با Compatibility Layer؛ اگر `team_id` قدیمی Not-Null یا شرط دسترسی باشد، از Scope/adapter سازگار استفاده و تا اثبات ایمنی حذف نشود.
4. **P0-012:** Static Role Registry و Permission Resolver server-side؛ تست ماتریسی و audit تمام RPC، Export، thumbnail، websocket، ShareLink، DevMode. **قبل از Rollout عمومی الزامی**.
5. **P0-013:** Dashboard/Org/Project/Team Member UI؛ هیچ Permission Toggle per-user.
6. **P0-014:** Branch metadata، parent snapshot، contributor collaboration و Native Working File Adapter با تست Copy ID/References.
7. **P0-015:** Semantic snapshots، Review Requests، Approvals، notifications و Audit.
8. **P0-016:** Developer Handoff + targeted comments + acknowledgment / re-open + Dev Mode.
9. **P0-017:** Full-branch Merge Engine با Three-way conflict detection، atomic snapshots، rollback، provenance؛ ابتدا Pilot در فایل آزمایشی.
10. **P0-018:** Historical branch creation، archive/restore، per-shape attribution UI؛ سپس انتخابی Page/Shape Merge در صورت پذیرش جداگانه.

برای هر گام: migration forward/backward یا restore plan، seed، integration، permission-negative tests، browser acceptance، benchmark، telemetry، rollout flag، no-Docker، no parallel editor، Git commit، CTO review. دادهٔ واقعی بدون Backup و Dry Run تغییر نکند.

## 13. Acceptance Scenarios / Invariants

| سناریو | نتیجهٔ موردانتظار |
|---|---|
| User A سازمان O می‌سازد | A مالک و تنها Owner فعال O می‌شود |
| A پروژه مستقل P می‌سازد | P بدون Organization، با Owner، Logo/Description، فایل و تیم محلی |
| تیم Org-O به Project-O افزوده شود | فقط با Org Team Membership معتبر، مجاز |
| تیم Org-X به Project-O افزوده شود | HTTP 403/Domain Error؛ هیچ رابطه‌ای نوشته نشود |
| فرد خارجی مستقیماً به Project-O دعوت شود | فقط همان Project را ببیند، نه Organization Directory یا Projects دیگر |
| عضو Org-O بدون Project Grant بخواهد File دیگری را بخواند | DENY در RPC/Export/WS حتی با URL مستقیم |
| عضو Team از Project حذف شود | Token و Cache و WS مسیر فایل فوراً/در مرز revoke مجدد Authorize شوند |
| Head با نقش خود Main را ویرایش کند | تغییر ذخیره شود و Actor Attribution ثبت شود |
| UX/UI Designer در Review-enabled File کار کند | Main Read-only و Branch Editable؛ امکان Submit Review |
| Contributor دوم به Branch دعوت شود | هردو Save کنند؛ تاریخچهٔ تغییرات هر دو محفوظ |
| Designer Tag `1.2.0` بسازد | Snapshot immutable؛ نمی‌توان Tag را به Payload متفاوت منتقل کرد |
| تغییر بعد از Approval وارد Branch شود | Approval قبلی STALE؛ Merge ممنوع تا Review جدید |
| Developer روی Handoff کامنت Blocker بگذارد | تا Resolve توسط Designer و Verify توسط همان Developer، Handoff ACCEPTED نشود |
| Developer Handoff را بپذیرد | تنها Handoff ACCEPTED؛ هیچ اختیار Merge افزوده نشود |
| Main و Branch روی یک property اختلاف داشته باشند | Conflict؛ Merge ممنوع بدون Resolution معتبر |
| Merge با expected main revision کهنه انجام شود | رد optimistic concurrency و Rebase/preview مجدد |
| Branch بعد Merge Archive شود | Main و Snapshots/Review/Comments/Attribution حفظ شوند |
| ایجاد Branch جدید از Snapshot تاریخی Parent آرشیوشده | مجاز با Lineage معتبر؛ Parent mutate نشود |
| UI Dev Mode شکل Merge‌شده را نشان دهد | Designer/Contributors، Reviewer، Developer و Conversation قابل مشاهده، پس از ACL |

## 14. ریسک‌ها و مرزهای غیرقابل‌مذاکره

- **P0 امنیت:** مدل فعلی Penpot به Team grants برای Projectها وابسته است. تغییر UI بدون جایگزینی AuthZ Server باعث افشای داده خواهد شد.
- **P0 صحت داده:** Branch به معنی copy UI ساده نیست؛ native file references، symbol library، images، fonts و IDs باید در clone و merge سازگار بمانند.
- **P0 Merge correctness:** هیچ Merge خودکار بدون Conflict Detection/atomic apply/rollback و تست property-based مجاز نیست.
- **P1 پردازش همزمان:** approvals/handoff snapshot-bound؛ تغییرات پس از تأیید باعث invalidation می‌شوند.
- **P1 امنیت Handoff:** Notification و Mention فقط برای کاربران دارای Scope Authorization؛ بدون افشای file/project name.
- **P1 منابع:** Snapshot retention/GC، thumbnail، storage quota، migration/backups و cache به‌صورت کنترل‌شده.
- **P1 وابستگی تاریخی:** EMSDK Native Renderer rebuild هنوز qualified نشده؛ artifacts موجود باید حفظ شوند.
- **P1 License/source:** بررسی وابستگی به قابلیت‌های Penpot Enterprise و License؛ صرفاً از Source مجاز و قابلیت‌های قابل‌توسعه استفاده شود.
- **توسعه:** تنها canonical `Logos-Penpot-Native` و Runtime اصلی؛ no Docker، no independent prototype، no Big-Bang schema/engine rewrite.

## 15. تصمیم‌های باز (باید قبل از implementation lock پاسخ داده شوند)

1. **سؤال ۹:** Direct Project Role بالاتر از Team Role باشد (پیشنهاد)، یا ترکیب مجوزها با سقف مجاز؟ تکلیف چند Team با نقش متفاوت؟
2. **سؤال‌های ۱۱/۱۷:** حذف `PRODUCT_DESIGNER` قطعی است؟ `UX_UI_DESIGNER` قطعاً باقی می‌ماند و Review submit می‌کند؟ `UX_RESEARCHER` باقی بماند یا حذف شود؟
3. **سؤال ۱۲:** مالک Project/File «مالک دائمی Main» باشد و Designer «مسئول Branch»، یا مالکیت مستقل فایل توسط Designer؟
4. **Merge Order:** Handoff به Developer در همهٔ فایل‌های Review-enabled الزامی است یا فقط وقتی Designer انتخاب می‌کند؟ قبل/بعد Merge؟
5. **Merge Authority:** Designer بعد از Review+Handoff مجاز به Execute Merge باشد یا فقط Head اجرا کند و Designer زمان/درخواست را تعیین کند؟ آیا Head حق bypass معمول دارد؟ پیشنهاد: هیچ bypass خودکار نباشد.
6. **Organization Team Role:** آیا Teamی که نقش Head گرفته، همهٔ اعضایش Approver می‌شوند؟ پیشنهاد امنیتی: Approve/Merge مستلزم Role فردی صریح و Separation of Duties باشد.
7. **Project Read Visibility:** آیا Org Owner/Admin می‌توانند به محتوای Projectهای محرمانه بدون عضویت Project دسترسی پیدا کنند؟ پیشنهاد: Governance و Content permission جدا باشند.
8. **Semantic Version:** SemVer Branch tagها دستی و immutable باشند و Main Release نسخه جدا داشته باشد (پیشنهاد)، یا هر Save باید نسخه Semantic جدید بگیرد؟ پیشنهاد: SemVer فقط Snapshotهای release-like، نه هر Save.

## 16. دستور متمرکز بعدی به Codex: فقط Discovery/ADR، نه Feature Implementation

**Task:** `LOGOS-P0-008C-ARCH — Organization & Workflow Architecture Qualification`  
**Branch suggestion:** `architecture/logos-org-project-branching-adr`  
**Base:** latest clean canonical Logos HEAD, with stable rollback to `e9f21b8c615743959c67a91dea7cd4a880e18669`.

- Source audit روی `frontend`, `backend`, `common`, `exporter`, `render-wasm` و migrationهای اصلی (بدون حدس در مسیر واقعی Functionها).
- نقشهٔ دقیق Existing vs Proposed برای Membership، Team/Project/File IDs، Permissions، Version History، Comments، File Duplication، Presence/Collaboration و Save Protocol.
- ADRهای Organization/Standalone Project Scope، Static Role Engine، Branch Storage/Lineage، Review/Handoff, Three-way Merge, Provenance.
- threat model با سناریوهای مستقیم API، ShareLink، Exporter، WS، Thumbnail و invite.
- migration plan افزایشی با backward compatibility و rollback؛ هزینهٔ داده و موارد Enterprise/License را شفاف مشخص کند.
- **هیچ Domain Schema Migration، Backend/Auth تغییر، UI Feature، Duplicate Editor و Docker در این Task مجاز نیست.**
- Deliverables: `docs/architecture/LOGOS_ORGANIZATION_PROJECT_DOMAIN.md`, `docs/architecture/LOGOS_ACCESS_CONTROL_ADR.md`, `docs/architecture/LOGOS_BRANCH_VERSION_REVIEW_ADR.md`, `docs/architecture/LOGOS_MIGRATION_IMPACT_REPORT.md`, `docs/reports/p0-008/DOMAIN_IMPLEMENTATION_READINESS.md` (اگر فایل موجود است، همان را به‌روز کند).
- Tests: existing smoke و source-provenance checks؛ no product changes expected. DoD: همهٔ موجودیت‌ها، FKها، auth paths، خطرهای migration و تصمیم‌های باز map شده و CTO review گرفته باشد.

**State:** `ARCHITECTURE PROPOSED — IMPLEMENTATION NOT AUTHORIZED`.
