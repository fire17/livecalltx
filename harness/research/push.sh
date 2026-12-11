#!/bin/bash
# Safe push for shield-research: stashes ONLY if the tree is dirty, under a unique name, and pops only that entry.
# (2026-12-12 01:31 lesson: bare `git stash; ...; git stash pop` on a clean tree popped someone else's old
#  'shieldapp-wip' stash; it was restored to HEAD untouched and the foreign stash entry kept.)
cd "$(git rev-parse --show-toplevel)" || exit 1
name="shield-research-tmp-$$"
if [ -n "$(git status --porcelain --untracked-files=no)" ]; then git stash push -q -m "$name"; fi
git pull --rebase -q origin clone/livecalltxb && git push -q origin HEAD:refs/heads/clone/livecalltxb; rc=$?
ref=$(git stash list | grep -m1 "$name" | cut -d: -f1)
[ -n "$ref" ] && git stash pop -q "$ref"
git log --oneline -1; git rev-list --left-right --count HEAD...origin/clone/livecalltxb
exit $rc
