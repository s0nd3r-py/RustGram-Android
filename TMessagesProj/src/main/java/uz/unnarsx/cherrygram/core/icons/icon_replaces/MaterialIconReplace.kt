package uz.unnarsx.cherrygram.core.icons.icon_replaces

import org.telegram.messenger.R

/** Official Material Symbols Rounded, 400 weight / 24 optical size, FILL 0 or 1. */
class MaterialIconReplace(filled: Boolean) : BaseIconReplace() {
    override val replaces = HashMap<Int, Int>()

    init {
        fun aliases(rounded: Int, solid: Int, vararg originals: Int) {
            val replacement = if (filled) solid else rounded
            originals.forEach { replaces[it] = replacement }
        }
        aliases(R.drawable.rust_material_rounded_more_vert, R.drawable.rust_material_filled_more_vert,
            R.drawable.ic_ab_other)
        aliases(R.drawable.rust_material_rounded_search, R.drawable.rust_material_filled_search,
            R.drawable.outline_header_search, R.drawable.msg_search, R.drawable.smiles_inputsearch)
        aliases(R.drawable.rust_material_rounded_arrow_back, R.drawable.rust_material_filled_arrow_back,
            R.drawable.ic_ab_back)
        aliases(R.drawable.rust_material_rounded_call, R.drawable.rust_material_filled_call,
            R.drawable.ic_call, R.drawable.profile_phone, R.drawable.chat_calls_voice,
            R.drawable.msg_calls, R.drawable.msg_calls_regular, R.drawable.msg_callback, R.drawable.calls_menu_phone)
        aliases(R.drawable.rust_material_rounded_videocam, R.drawable.rust_material_filled_videocam,
            R.drawable.profile_video, R.drawable.chat_calls_video, R.drawable.calls_video,
            R.drawable.msg_videocall, R.drawable.msg2_videocall)
        aliases(R.drawable.rust_material_rounded_chat, R.drawable.rust_material_filled_chat,
            R.drawable.msg_message, R.drawable.msg_msgbubble, R.drawable.msg_msgbubble2,
            R.drawable.msg_msgbubble3, R.drawable.profile_newmsg)
        aliases(R.drawable.rust_material_rounded_contacts, R.drawable.rust_material_filled_contacts,
            R.drawable.msg_contacts)
        aliases(R.drawable.rust_material_rounded_person, R.drawable.rust_material_filled_person,
            R.drawable.msg_openprofile, R.drawable.msg_folders_private)
        aliases(R.drawable.rust_material_rounded_settings, R.drawable.rust_material_filled_settings,
            R.drawable.msg_settings, R.drawable.msg_settings_old, R.drawable.smiles_tab_settings)
        aliases(R.drawable.rust_material_rounded_edit, R.drawable.rust_material_filled_edit,
            R.drawable.msg_edit, R.drawable.group_edit, R.drawable.group_edit_profile)
        aliases(R.drawable.rust_material_rounded_delete, R.drawable.rust_material_filled_delete,
            R.drawable.msg_delete)
        aliases(R.drawable.rust_material_rounded_content_copy, R.drawable.rust_material_filled_content_copy,
            R.drawable.msg_copy, R.drawable.msg_copy_filled)
        aliases(R.drawable.rust_material_rounded_reply, R.drawable.rust_material_filled_reply,
            R.drawable.menu_reply, R.drawable.input_reply, R.drawable.msg_reply_small, R.drawable.filled_button_reply)
        aliases(R.drawable.rust_material_rounded_forward, R.drawable.rust_material_filled_forward,
            R.drawable.msg_forward, R.drawable.input_forward)
        aliases(R.drawable.rust_material_rounded_share, R.drawable.rust_material_filled_share,
            R.drawable.msg_share, R.drawable.msg_share_filled, R.drawable.msg_shareout,
            R.drawable.msg_header_share, R.drawable.share)
        aliases(R.drawable.rust_material_rounded_attach_file, R.drawable.rust_material_filled_attach_file,
            R.drawable.input_attach, R.drawable.msg_input_attach2)
        aliases(R.drawable.rust_material_rounded_send, R.drawable.rust_material_filled_send,
            R.drawable.ic_send, R.drawable.attach_send, R.drawable.msg_send)
        aliases(R.drawable.rust_material_rounded_mood, R.drawable.rust_material_filled_mood,
            R.drawable.input_smile, R.drawable.smiles_tab_smiles, R.drawable.msg_emoji_smiles,
            R.drawable.msg_smile_status, R.drawable.msg2_smile_status)
        aliases(R.drawable.rust_material_rounded_notifications, R.drawable.rust_material_filled_notifications,
            R.drawable.msg_notifications, R.drawable.msg2_notifications, R.drawable.notifications_on,
            R.drawable.input_notify_on, R.drawable.msg_unmute)
        aliases(R.drawable.rust_material_rounded_notifications_off, R.drawable.rust_material_filled_notifications_off,
            R.drawable.input_notify_off, R.drawable.msg_mute, R.drawable.list_mute, R.drawable.msg_silent)
        aliases(R.drawable.rust_material_rounded_lock, R.drawable.rust_material_filled_lock,
            R.drawable.ic_lock_header, R.drawable.list_secret, R.drawable.msg_secret, R.drawable.msg2_secret)
        aliases(R.drawable.rust_material_rounded_bookmark, R.drawable.rust_material_filled_bookmark,
            R.drawable.msg_saved, R.drawable.chats_saved, R.drawable.outline_saved_24)
        aliases(R.drawable.rust_material_rounded_folder, R.drawable.rust_material_filled_folder,
            R.drawable.files_folder, R.drawable.msg_folders, R.drawable.msg2_folder)
        aliases(R.drawable.rust_material_rounded_archive, R.drawable.rust_material_filled_archive,
            R.drawable.msg_archive, R.drawable.chats_archive, R.drawable.msg_folders_archive)
        aliases(R.drawable.rust_material_rounded_qr_code, R.drawable.rust_material_filled_qr_code,
            R.drawable.msg_qrcode, R.drawable.msg_qr_mini, R.drawable.msg_mini_qr)
    }
}
