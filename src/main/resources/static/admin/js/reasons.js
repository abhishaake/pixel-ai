// Why something could not be made, in words: for Health, the messages and the tests of an effect.
const FAULT = 'A fault at the AI company', AWAY = 'The AI company was not there', LONG = 'It took too long', INPUT = 'The AI company does not take what we send. Look at the settings of the model'
const UNREAD = 'The AI company could not read our picture or video'
const REASONS = {
  // ---- What the AI company said
  content_policy_violation: 'The AI company refused it', no_media_generated: 'The AI company sent nothing back', face_detection_error: 'The AI company found no face',
  generation_timeout: LONG, request_timeout: LONG, startup_timeout: LONG,
  internal_server_error: FAULT, internal_error: FAULT, downstream_service_error: FAULT, runner_disconnected: FAULT, runner_connection_refused: FAULT, runner_connection_error: FAULT, runner_connection_timeout: FAULT,
  runner_incomplete_response: FAULT, runner_server_error: FAULT, runner_scheduling_failure: AWAY, downstream_service_unavailable: AWAY, client_disconnected: 'The connection was cut', client_cancelled: 'It was stopped',
  value_error: INPUT, input_value_error: INPUT, missing: INPUT, bad_request: INPUT, greater_than: INPUT, greater_than_equal: INPUT, less_than: INPUT, less_than_equal: INPUT, multiple_of: INPUT, one_of: INPUT,
  feature_not_supported: INPUT, sequence_too_short: INPUT, sequence_too_long: INPUT, endpoint: INPUT, input: INPUT, 'start-within': INPUT,
  image_load_error: UNREAD, file_download_error: UNREAD, unsupported_image_format: UNREAD, unsupported_video_format: UNREAD, image_too_small: 'Our picture was too small for the AI company',
  image_too_large: 'Our picture was too large for the AI company', file_too_large: 'Our file was too large for the AI company', video_duration_too_long: 'Our video was too long for the AI company',
  video_duration_too_short: 'Our video was too short for the AI company', 'no-key': 'The server has no key for the AI company', connection: AWAY, answer: 'We did not understand the answer of the AI company',
  address: 'We did not understand the answer of the AI company',
  // ---- What we found
  result: 'The result was not allowed', later: 'It could not be made just then', nothing: 'Nothing came back', 'time-limit': LONG,
  'no-file': 'The result had no file', 'file-address': 'The result came from an unknown address', 'file-type': 'The result was an unknown kind of file', 'file-broken': 'The result was a broken file',
  'too-large': 'The result was too large', empty: 'The result was an empty file', 'no-answer': 'The result could not be fetched', 'answer-size': 'The answer was too large',
  credits: 'There were not enough credits',
  // ---- What was wrong with a photo, a clip, words or a switch
  unsafe: 'The photo, the video or the words are not allowed', unreadable: 'The photo or the video could not be opened', small: 'The photo or the video is too small', short: 'The video is too short',
  nobody: 'Nobody can be seen clearly in the video', several: 'There is more than one person in the video', known: 'It looks like a well-known person', adult: 'Somebody in it may be under 18',
  face: 'There is no clear face in the photo', faces: 'There is more than one face in the photo', person: 'There is a person in the photo of a pet or a thing', language: 'The words are not in English',
  words: 'The words are not allowed',
  agree: 'A switch that must be on is off', stopped: 'This person was stopped'
}
const ANSWER = /^http-(\d{3})$/
export const hasWords = code => Object.hasOwn(REASONS, code) || ANSWER.test(code)
/** A code without words of ours is shown as it is. */
export const reasonWords = code => (Object.hasOwn(REASONS, code) ? REASONS[code] : ANSWER.test(code) ? `The AI company answered with the error ${ANSWER.exec(code)[1]}` : String(code).replace(/[-_]+/g, ' '))
