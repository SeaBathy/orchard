package app.lawnchair.ui.preferences.about

import androidx.annotation.StringRes
import com.android.launcher3.R

/**
 * A member of the Lawnchair team, credited on Orchard's About screen (Orchard is based on
 * Lawnchair).
 *
 * Orchard shows names and roles only: unlike upstream Lawnchair it doesn't load profile photos or
 * GitHub activity, so opening About makes no network request. Tapping a row opens [socialUrl] in
 * the browser, which is the user's choice.
 *
 * @param name The name of the team member.
 * @param role The [Role] of the team member within the Lawnchair project.
 * @param socialUrl The team member's profile page or website.
 */
data class TeamMember(
    val name: String,
    val role: Role,
    val socialUrl: String,
)

/**
 * The role of a team member within the Lawnchair project.
 *
 * @param descriptionResId The resource ID of the string describing the role.
 */
enum class Role(@StringRes val descriptionResId: Int) {
    Development(descriptionResId = R.string.development),
    DevOps(descriptionResId = R.string.devops),
    QuickSwitchMaintenance(descriptionResId = R.string.quickswitch_maintenance),
    Support(descriptionResId = R.string.support),
    SupportAndPr(descriptionResId = R.string.support_and_pr),
}

/** The Lawnchair team as listed in Lawnchair's own About screen. */
internal val lawnchairTeam = listOf(
    TeamMember(
        name = "Amogh Lele",
        role = Role.Development,
        socialUrl = "https://www.linkedin.com/in/amogh-lele/",
    ),
    TeamMember(
        name = "Antonio J. Roa Valverde",
        role = Role.Development,
        socialUrl = "https://x.com/6020peaks",
    ),
    TeamMember(
        name = "David Sn",
        role = Role.DevOps,
        socialUrl = "https://codebucket.de",
    ),
    TeamMember(
        name = "Zongle Wang",
        role = Role.Development,
        socialUrl = "https://github.com/Goooler",
    ),
    TeamMember(
        name = "Harsh Shandilya",
        role = Role.Development,
        socialUrl = "https://github.com/msfjarvis",
    ),
    TeamMember(
        name = "John Andrew Camu (MrSluffy)",
        role = Role.Development,
        socialUrl = "https://github.com/MrSluffy",
    ),
    TeamMember(
        name = "Kshitij Gupta",
        role = Role.Development,
        socialUrl = "https://x.com/Agent_Fabulous",
    ),
    TeamMember(
        name = "Manuel Lorenzo",
        role = Role.Development,
        socialUrl = "https://x.com/noloman",
    ),
    TeamMember(
        name = "paphonb",
        role = Role.Development,
        socialUrl = "https://x.com/paphonb",
    ),
    TeamMember(
        name = "raphtlw",
        role = Role.Development,
        socialUrl = "https://x.com/raphtlw",
    ),
    TeamMember(
        name = "Rhyse Simpson",
        role = Role.QuickSwitchMaintenance,
        socialUrl = "https://x.com/skittles9823",
    ),
    TeamMember(
        name = "Pun Butrach",
        role = Role.Development,
        socialUrl = "https://github.com/validcube",
    ),
    TeamMember(
        name = "SuperDragonXD",
        role = Role.Development,
        socialUrl = "https://github.com/SuperDragonXD",
    ),
    TeamMember(
        name = "Yasan Glass",
        role = Role.Development,
        socialUrl = "https://yasan.glass",
    ),
    TeamMember(
        name = "Daniel Souza",
        role = Role.Support,
        socialUrl = "https://github.com/DanGLES3",
    ),
    TeamMember(
        name = "Giuseppe Longobardo",
        role = Role.Support,
        socialUrl = "https://github.com/joseph-20",
    ),
    TeamMember(
        name = "Rik Koedoot",
        role = Role.SupportAndPr,
        socialUrl = "https://x.com/rikkoedoot",
    ),
)
