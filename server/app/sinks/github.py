from __future__ import annotations

import asyncio
import base64
from dataclasses import dataclass

import httpx

from app.config import Settings


class GitHubSinkError(RuntimeError):
    """Raised when committing or updating a transcript file on GitHub fails."""


@dataclass
class GitHubCommitResult:
    path: str
    html_url: str
    sha: str


class GitHubMarkdownSink:
    """Commits and updates Obsidian-compatible Markdown transcripts via GitHub Contents API."""

    def __init__(self, settings: Settings) -> None:
        self._enabled = settings.is_github_configured
        self._token = settings.github_token.strip()
        self._owner = settings.github_owner.strip()
        self._repo = settings.github_repo.strip()
        self._branch = settings.github_branch.strip() or "main"
        self._write_lock = asyncio.Lock()

    @property
    def enabled(self) -> bool:
        return self._enabled

    def _headers(self) -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self._token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
        }

    def _contents_url(self, path: str) -> str:
        clean_path = path.lstrip("/")
        return f"https://api.github.com/repos/{self._owner}/{self._repo}/contents/{clean_path}"

    async def get_file(self, path: str) -> tuple[str, str] | None:
        """Returns (decoded_content, sha) or None if the file does not exist."""
        if not self._enabled:
            return None
        async with httpx.AsyncClient(timeout=20.0) as client:
            resp = await client.get(
                self._contents_url(path),
                headers=self._headers(),
                params={"ref": self._branch},
            )
            if resp.status_code == 404:
                return None
            if resp.status_code != 200:
                raise GitHubSinkError(
                    f"GitHub 读取文件失败 (HTTP {resp.status_code}): {resp.text[:240]}",
                )
            data = resp.json()
            encoded = str(data.get("content") or "").replace("\n", "")
            decoded = base64.b64decode(encoded).decode("utf-8") if encoded else ""
            return decoded, str(data["sha"])

    async def put_file(
        self,
        *,
        path: str,
        content: str,
        commit_message: str,
        existing_sha: str | None = None,
    ) -> GitHubCommitResult | None:
        if not self._enabled:
            return None

        # Serialize GitHub commits within this process and auto-retry on 409 branch head races
        async with self._write_lock:
            sha = existing_sha
            last_err = ""
            for attempt in range(1, 5):
                if sha is None:
                    existing = await self.get_file(path)
                    if existing is not None:
                        sha = existing[1]

                payload: dict[str, str] = {
                    "message": commit_message,
                    "content": base64.b64encode(content.encode("utf-8")).decode("ascii"),
                    "branch": self._branch,
                }
                if sha:
                    payload["sha"] = sha

                async with httpx.AsyncClient(timeout=25.0) as client:
                    resp = await client.put(
                        self._contents_url(path),
                        headers=self._headers(),
                        json=payload,
                    )
                    if resp.status_code in (200, 201):
                        body = resp.json()
                        content_obj = body.get("content") or {}
                        html_url = str(
                            content_obj.get("html_url")
                            or f"https://github.com/{self._owner}/{self._repo}/blob/{self._branch}/{path}",
                        )
                        new_sha = str(content_obj.get("sha") or "")
                        return GitHubCommitResult(path=path, html_url=html_url, sha=new_sha)

                    last_err = f"GitHub 写入失败 (HTTP {resp.status_code}): {resp.text[:240]}"
                    if resp.status_code == 409 and attempt < 4:
                        sha = None
                        await asyncio.sleep(0.8 * attempt)
                        continue
                    raise GitHubSinkError(last_err)

            raise GitHubSinkError(last_err)
