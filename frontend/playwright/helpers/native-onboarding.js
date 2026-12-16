// The native acceptance specs reuse a saved session. When that session belongs
// to a disposable account that has not finished onboarding yet, the Dashboard
// opens behind the onboarding questions modal and the team choice modal, and
// pointer events never reach the controls underneath (historical P0-044
// blocker). Complete those native steps as a real user would instead of
// turning the feature off.

const QUESTIONS_OVERLAY = '[class*="onboarding_questions__modal-overlay"]';
const TEAM_CHOICE_OVERLAY = '[class*="onboarding_team_choice__modal-overlay"]';

async function visible(locator, timeout = 2000) {
  try {
    await locator.waitFor({ state: "visible", timeout });
    return true;
  } catch {
    return false;
  }
}

async function nextEnabled(page) {
  const submit = page.locator('button[name="submit"]');
  await submit.waitFor({ state: "visible", timeout: 10000 });
  await submit.and(page.locator(":enabled")).waitFor({ timeout: 10000 });
  await submit.click();
}

async function answerQuestions(page) {
  const overlay = page.locator(QUESTIONS_OVERLAY);

  // Step 1: expected use, then the role combobox.
  await page.locator('label[for="expected-use-personal"]').click();
  await page.locator('[role="combobox"]').click();
  await page
    .locator('[role="option"]', { hasText: "Product or UX design" })
    .click();
  await nextEnabled(page);

  // Step 2: the most used design tool (image radios).
  await page.locator('label[for^="experience-design-tool-"]').first().click();
  await nextEnabled(page);

  // Step 3: where to get started (image radios) and START.
  await page.locator('label[for^="start-with-"]').first().click();
  await nextEnabled(page);

  await overlay.waitFor({ state: "detached", timeout: 15000 });
}

async function skipTeamChoice(page) {
  const overlay = page.locator(TEAM_CHOICE_OVERLAY);
  await overlay
    .getByText(/continue without team/i)
    .first()
    .click();
  await overlay.waitFor({ state: "detached", timeout: 15000 });
}

// Completes whichever onboarding modal is showing, if any. Safe to call after
// every Dashboard load: an account that already finished onboarding gets no
// action. Returns which steps ran: { questions, teamChoice }.
export async function completeOnboardingIfPresent(page) {
  const result = { questions: false, teamChoice: false };

  const questions = page.locator(QUESTIONS_OVERLAY);
  if (await visible(questions)) {
    await answerQuestions(page);
    result.questions = true;
  }

  const teamChoice = page.locator(TEAM_CHOICE_OVERLAY);
  if (await visible(teamChoice)) {
    await skipTeamChoice(page);
    result.teamChoice = true;
  }

  return result;
}
