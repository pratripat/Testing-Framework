from pptx import Presentation
from pptx.util import Inches, Pt
from pptx.enum.text import PP_PARAGRAPH_ALIGNMENT
from pptx.dml.color import RGBColor
import matplotlib.pyplot as plt

prs = Presentation()
prs.slide_width = Inches(13.33)
prs.slide_height = Inches(7.5)

# helper
def add_slide(title, bullets, notes):
    slide_layout = prs.slide_layouts[1]
    slide = prs.slides.add_slide(slide_layout)
    slide.shapes.title.text = title
    body = slide.shapes.placeholders[1].text_frame
    body.clear()
    for i, b in enumerate(bullets):
        p = body.add_paragraph() if i>0 else body.paragraphs[0]
        p.text = b
        p.font.size = Pt(18)
        p.level = 0
    # notes
    notes_slide = slide.notes_slide
    notes_slide.notes_text_frame.text = notes
    return slide

# Slide 1
add_slide(
    'Integration Testing Framework: Overview',
    [
        'Purpose: end-to-end integration tests for microservices using Testcontainers + WireMock',
        'Scope: banking-platform services, custom dummy services, and shared integration-test-framework',
        'Delivery: reproducible local and CI test runs via a standard test runner script'
    ],
    'Introduce the need for realistic integration tests for microservice architectures. Explain that this framework enables running services with realistic dependencies locally and in CI.'
)

# Slide 2
add_slide(
    'How it works — High-level architecture',
    [
        'Testcontainers spins up production-like dependencies (Postgres, other infra) in disposable containers',
        'WireMock simulates external HTTP partners with deterministic stubs and verifies interactions',
        'Integration-test-framework orchestrates lifecycle, metadata sharing, and dummy partner services'
    ],
    'Explain isolated JVM tests and containerized dependencies. Emphasize deterministic stubbing via WireMock, enabling reliable tests without live external systems.'
)

# Slide 3 - Key components
add_slide(
    'Key components',
    [
        'integration-test-framework: test lifecycle, TestContext, shared utilities',
        'banking-platform services: real application code + dummy partner services for controlled responses',
        'WireMock stubs: mock downstream APIs and verify expected HTTP interactions',
        'rebuilt-and-test.sh: convenience wrapper to build and run the end-to-end suite'
    ],
    'Point to repo folders: integration-test-framework/, banking-platform/, and the test runner script. Mention where to find WireMock mappings and dummy services.'
)

# Slide 4 - Typical test flow
add_slide(
    'Typical test flow',
    [
        'Setup: start Testcontainers-managed databases and infrastructure containers',
        'Start WireMock and dummy services that provide deterministic responses',
        'Run tests which exercise real service endpoints and business logic',
        'Verify: downstream HTTP calls, DB state, and API contracts; then teardown containers'
    ],
    'Walk the audience through a single test: setup (containers + stubs), execute, assert, and teardown. Mention logs and reproducibility.'
)

# Slide 5 - Benefits
add_slide(
    'Benefits',
    [
        'Realistic, repeatable environments that exercise full-stack behavior',
        'Isolation from live external systems using WireMock for deterministic tests',
        'Fast local iteration and CI-friendly runs via Testcontainers',
        'Easier debugging using container logs and consistent environments'
    ],
    'Stress how this reduces flakiness, surfaces integration issues early, and enables confident refactoring.'
)

# Slide 6 - Common uses
add_slide(
    'Common uses / ideal scenarios',
    [
        'End-to-end validation for microservice interactions and workflows (example: funds transfer)',
        'Contract testing and backward-compatibility checks for APIs',
        'Validate DB migrations, transactional behaviour, and idempotency',
        'Test retry, backoff, and failure-handling strategies against simulated downstream failures'
    ],
    'Use the funds transfer example: show how a request flows through services, adds DB records, and triggers downstream calls verified by WireMock.'
)

# Slide 7 - Quickstart
add_slide(
    'Quickstart: prerequisites & run',
    [
        'Prereqs: Java JDK, Maven, Docker daemon (Testcontainers requires Docker), Git',
        'Clone repo and ensure Docker resources (CPU/memory) are sufficient for containers',
        'Run full suite: ./rebuilt-and-test.sh (builds modules and runs integration tests)',
        'Module-level runs: mvn -pl <module> test or run test classes from IDE for faster iteration'
    ],
    'Recommend running a single failing test first to speed feedback. Remind to allocate Docker resources and use suitable JDK version.'
)

# Slide 8 - Writing tests & extending
add_slide(
    'Writing tests & extending',
    [
        'Create tests under banking-integration-tests using @SpringBootTest and Testcontainers annotations',
        'Configure WireMock stubs for external endpoints and assert interactions (request bodies, headers, counts)',
        'Use TestContext.recordMetadata/getTestMetadata to share values across tests in a suite',
        'Add dummy partner services under banking-platform when needed to simulate complex behaviours'
    ],
    'Show a short pattern: stub setup → exercise SUT → verify HTTP and DB → record metadata for downstream assertions.'
)

# Slide 9 - Best practices & gotchas
add_slide(
    'Best practices & gotchas',
    [
        'Either compile with -parameters or explicitly name @PathVariable/@RequestParam to avoid binding errors',
        'Use unique idempotency keys per test to avoid cross-test interference and stale WireMock state',
        'Prefer DB-enforced idempotency (unique constraints/upserts) for production; tests may use synchronization',
        'Keep WireMock stub paths and client endpoints in sync to avoid 404s during verification'
    ],
    'Explain typical pitfalls that were encountered and fixed: parameter binding, endpoint mismatches, idempotency race conditions.'
)

# Slide 10 - Troubleshooting checklist
add_slide(
    'Troubleshooting checklist',
    [
        'Parameter binding errors → check controller annotations or compile with -parameters',
        'Missing WireMock requests → confirm idempotency keys and stub lifecycle',
        '404/endpoint mismatches → compare client URL vs test stub path',
        'Missing metadata between tests → ensure TestContext suite metadata is used correctly'
    ],
    'Recommend running a single test in IDE, inspecting Testcontainers logs (they are printed to stdout), and verifying WireMock received requests using logs or saved mappings.'
)

# Slide 11 - Roadmap / improvements
add_slide(
    'Roadmap / recommended improvements',
    [
        'Implement DB-enforced idempotency (unique constraint or upsert) rather than synchronized blocks for robustness',
        'Add explicit suite-level API for sharing metadata to avoid accidental coupling',
        'Add CI job matrix to run on different resource profiles and nightly full-suite runs',
        'Publish an onboarding guide and troubleshooting documentation for contributors'
    ],
    'Prioritize production-safe changes and clearer APIs. Suggest small, incremental work items and add them to the repo TODOs.'
)

# Slide 12 - How teams can adopt
add_slide(
    'How teams can adopt this framework',
    [
        'Small teams: run nightly regression and pre-merge integration checks locally',
        'Large orgs: centralize common mocks and dummy services, reuse TestContext utilities',
        'Onboarding path: reproduce the funds-transfer demo and submit a PR that adds a small stub',
        'Encourage sharing of new stubs/dummy services through a central repo module'
    ],
    'Provide a suggested onboarding checklist for new teams: clone, run a demo test, inspect logs, create a simple stub, and open a PR.'
)

# Slide 13 - Closing & resources
add_slide(
    'Closing / resources',
    [
        'Repo branch with fixes and examples: fix/integration-test-failures',
        'Useful commands: git checkout <branch>, ./rebuilt-and-test.sh, mvn -Dtest=ClassName test',
        'Contact: code owners/maintainers and preferred PR workflow for contributing fixes'
    ],
    'Offer to run a live demo. Provide the exported slide deck and a one-page troubleshooting cheat sheet to the team.'
)

# Create a small architecture graphic with matplotlib and insert on a slide
labels = ['Tests (JVM)', 'Testcontainers', 'WireMock', 'Dummy Services', 'DBs']
values = [1,1,1,1,1]
fig, ax = plt.subplots(figsize=(6,2))
ax.bar(labels, values, color=['#4F81BD','#C0504D','#9BBB59','#8064A2','#F79646'])
ax.set_ylim(0,1.5)
ax.set_yticks([])
ax.set_title('Simplified architecture components')
for i, v in enumerate(values):
    ax.text(i, v+0.05, ' ', ha='center')
plt.tight_layout()
chart_path = 'architecture_chart.png'
plt.savefig(chart_path, dpi=150)
plt.close(fig)

# Add a slide with the chart
slide = prs.slides.add_slide(prs.slide_layouts[5])
slide.shapes.title.text = 'Architecture (visual)'
left = Inches(1)
top = Inches(1.4)
pic = slide.shapes.add_picture(chart_path, left, top, width=Inches(11))
slide.notes_slide.notes_text_frame.text = 'A simple visual to help new users map components in the framework. Explains Testcontainers, WireMock, dummy services and DBs.'

# Save presentation
fname = 'Integration_Testing_Framework.pptx'
prs.save(fname)
print(fname)
